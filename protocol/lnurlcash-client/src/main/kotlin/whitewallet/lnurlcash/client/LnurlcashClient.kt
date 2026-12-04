package whitewallet.lnurlcash.client

import fr.acinq.bitcoin.ByteVector32
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Authenticator
import okhttp3.ConnectionPool
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import whitewallet.lnurl.LnurlResponse
import whitewallet.lnurl.string
import whitewallet.lnurlcash.RevealsNoteSecret
import whitewallet.lnurlcash.protocol.FormRequest
import whitewallet.lnurlcash.protocol.HttpResult
import whitewallet.lnurlcash.protocol.MintingPayRequest
import whitewallet.lnurlcash.protocol.MutationClassifier
import whitewallet.lnurlcash.protocol.MutationOutcome
import whitewallet.lnurlcash.protocol.MutationType
import whitewallet.lnurlcash.protocol.NoteInfo
import whitewallet.lnurlcash.protocol.PresentedKey
import whitewallet.lnurlcash.protocol.ProtocolViolation
import whitewallet.lnurlcash.protocol.Registration
import whitewallet.lnurlcash.protocol.Requests
import whitewallet.lnurlcash.protocol.VerifyAnswer
import whitewallet.lnurlcash.protocol.WithdrawDiscovery

/**
 * The only place LNURLcash requests touch the network.
 *
 * Every mutation is an HTTP GET that burns its input, so transport-level retries are forbidden: a resend after a dropped connection could
 * be reported as "already spent" while the first attempt minted the outputs. The only retry is a bounded, byte-identical replay of a
 * rotate, split, merge or transfer, which LUD-25 and LUD-26 require a service to answer with its original success. A melt is never
 * replayed, nor any request carrying an invoice (`pr`), whatever type it is sent as: it may pay twice. Only a replay's success replaces an
 * unanswered attempt: a refused replay leaves the outcome ambiguous, since the first attempt may have landed.
 *
 * Servers close idle keep-alive connections (uvicorn after ~5 s), and OkHttp would otherwise reuse such a dead pooled connection after any
 * pause. So read-only requests retry once on a connection failure (they change nothing), on a fresh connection after dropping the idle
 * ones, which idled as long (a scan leaves several); mutations and registrations always go out on a fresh connection, never an idle pooled
 * one.
 *
 * OkHttp resends on its own in its follow-up logic, and each path is closed for any client passed in: a connection failure or a 408
 * (`retryOnConnectionFailure` must be off), redirects (never followed: a redirect comes back as it is), 401 and 407 (no challenge is
 * answered), a 503 with `Retry-After: 0` ([NoImmediateRetryAfter] drops the header), and a 421 or anything else ([SentOnce] fails a second
 * send of the same request before it is written).
 *
 * A note's spend (`k1`) leaves only with [mutate] (and [withdrawLink], for a link the user agreed to show its own service): whoever gets it
 * can claim the note, so a note is checked by its key ([lookup]). [SpendGuard], the last step before the wire, refuses any other request
 * carrying a spend, also one an interceptor of [http] rewrote.
 */
public class LnurlcashClient(
    http: OkHttpClient = defaultHttpClient(),
    private val mutationReplays: Int = 1,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val routes: Routes = Routes.Default,
) {
    init {
        require(!http.retryOnConnectionFailure) { "LNURLcash requests must not be retried by the HTTP client" }
        require(mutationReplays >= 0)
    }

    private val http: OkHttpClient =
        http
            .newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .authenticator(Authenticator.NONE)
            .proxyAuthenticator(Authenticator.NONE)
            .addNetworkInterceptor(NoImmediateRetryAfter)
            .addNetworkInterceptor(SentOnce)
            .addNetworkInterceptor(SpendGuard)
            .dns(NoOnionDns(http.dns))
            .build()

    /** Same settings and interceptors, but keeps no idle connections, so every request opens a fresh one. */
    private val freshConnectionHttp: OkHttpClient = this.http.newBuilder().connectionPool(ConnectionPool(0, 1, TimeUnit.SECONDS)).build()

    /**
     * The clients for each SOCKS route, pooled and fresh, built once from [http] and [freshConnectionHttp]: same settings, interceptors.
     */
    private val socksClients = ConcurrentHashMap<Pair<Route.Socks, Boolean>, OkHttpClient>()

    /** How often [dropConnections] was called. */
    private val drops = AtomicInteger(0)

    private fun clientFor(route: Route, fresh: Boolean): OkHttpClient =
        when (route) {
            Route.Direct -> if (fresh) freshConnectionHttp else http
            is Route.Socks -> {
                // Tor listens at another port after each start: the clients of a proxy no longer asked for aren't kept.
                socksClients.keys.removeIf { it.first != route }
                socksClients.getOrPut(route to fresh) {
                    // A SOCKS proxy given an unresolved address gets the host's name: OkHttp resolves nothing for it.
                    (if (fresh) freshConnectionHttp else http)
                        .newBuilder()
                        .proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress.createUnresolved(route.host, route.port)))
                        .connectTimeout(route.connectTimeoutMillis, TimeUnit.MILLISECONDS)
                        .readTimeout(route.readTimeoutMillis, TimeUnit.MILLISECONDS)
                        .build()
                }
            }
        }

    /**
     * Closes the connections kept open between requests, on every route (they share one pool): what is asked next opens its own. For when a
     * kept connection would tell a host more than a new one: after "Connect through Tor" is switched on, or for another wallet. A request
     * on its way keeps its connection until it has its answer, and that connection is closed then.
     */
    public suspend fun dropConnections() {
        drops.incrementAndGet()
        // Closing a pooled TLS connection writes to it: never on the caller's thread, which may be Android's main thread.
        withContext(io) { http.connectionPool.evictAll() }
    }

    /**
     * GETs [url] and parses the LNURL response. Only for read-only requests: retried once on a connection failure. Throws [IOException] if
     * both attempts fail.
     */
    public suspend fun get(url: String): LnurlResponse = read(Request.Builder().url(url).get().build())

    /**
     * GETs a withdraw link as it was given, `k1` included (LUD-03's first request), and parses the answer like [get]. Only for a link whose
     * `k1` is no note's spend, or one the user agreed to show to the link's own service: a note's spend otherwise only goes out with
     * [mutate]. Read-only, so retried once like [get].
     */
    @RevealsNoteSecret
    public suspend fun withdrawLink(url: String): LnurlResponse =
        read(Request.Builder().url(url).get().tag(SpendGuard.Mutation::class.java, SpendGuard.Mutation).build())

    /**
     * A read-only GET of a mint's own document (a note lookup, its discovery, its pay request). As for a mutation, only the mint's own
     * answer counts: a 2xx, with a `status` spelled `OK` or `ERROR` as LUD-01 has it. Anything else (a proxy's 502, a page that only looks
     * like an answer) is a [ProtocolViolation], never a refusal: a lookup answered `already in use` is the only proof a note was burned.
     */
    private suspend fun mintGet(url: String): LnurlResponse = read(Request.Builder().url(url).get().build(), mint = true)

    /**
     * A read-only [request] (see [readOnce]), its answer parsed as an LNURL response. Another service's refusal is read whatever its HTTP
     * status, so its reason can be shown; a [mint]'s only as [mintGet] says.
     */
    private suspend fun read(request: Request, mint: Boolean = false): LnurlResponse =
        when (val result = readOnce(request)) {
            is HttpResult.TransportFailure -> throw IOException(result.message)
            is HttpResult.Response -> {
                if (!mint)
                    return LnurlResponse.parse(result.body) ?: throw ProtocolViolation("not an LNURL response (HTTP ${result.status})")
                if (result.status !in 200..299) throw ProtocolViolation("not the mint's answer (HTTP ${result.status})")
                val response = LnurlResponse.parse(result.body) ?: throw ProtocolViolation("not an LNURL response (HTTP ${result.status})")
                val status = response.raw.string("status")
                val spelled = (response is LnurlResponse.Error && status == "ERROR") || (response is LnurlResponse.Ok && status == "OK")
                if ((response is LnurlResponse.Error || response is LnurlResponse.Ok) && !spelled) {
                    throw ProtocolViolation("not the mint's answer (status \"$status\")")
                }
                response
            }
        }

    /** The service's minting payRequest for its own identity (`_@host`). */
    public suspend fun servicePayRequest(host: String): MintingPayRequest = MintingPayRequest.from(mintGet(Requests.servicePayUrl(host)))

    /** The service's withdraw discovery document, which carries `mintPubkey` on the reference mints. */
    public suspend fun withdrawDiscovery(host: String): WithdrawDiscovery =
        WithdrawDiscovery.from(mintGet(Requests.serviceWithdrawDiscoveryUrl(host)))

    /**
     * The signing key the mint at [host] presents: the `mintPubkey` of its mint payRequest ([pay], if the caller has it, else asked), where
     * fd80cdd requires it. Only where that names none, its withdraw discovery's, which fd80cdd makes a MAY: a mint on 92e430f, as the
     * reference mints, shows its key only there. Throws [IOException] when the mint can't be reached, [ProtocolViolation] when the
     * payRequest names no key and the discovery isn't the mint's answer (that is no answer about its key).
     */
    public suspend fun mintKey(host: String, pay: MintingPayRequest? = null): PresentedKey =
        PresentedKey((pay ?: servicePayRequest(host)).mintPubkey ?: withdrawDiscovery(host).mintPubkey)

    /** Looks a note up by its output key without disclosing the spend. Throws NoteLookupError if unknown or spent. */
    public suspend fun lookup(withdrawUrl: String, q: ByteVector32): NoteInfo =
        NoteInfo.from(mintGet(Requests.lookup(withdrawUrl, q)), null)

    /** Asks a melt's LUD-21 `verify` [url] whether its payment settled. Throws NoteLookupError for the mint's error. Carries no spend. */
    public suspend fun verify(url: String): VerifyAnswer = VerifyAnswer.from(mintGet(url))

    /**
     * Sends a mutation URL built by [Requests] and classifies the outcome. The only request that carries a spend. Replayed when its answer
     * is lost, unless it is a melt: [type] says so, or the URL carrying an invoice (`pr`) does.
     */
    @RevealsNoteSecret
    public suspend fun mutate(type: MutationType, url: String): MutationOutcome {
        val request = Request.Builder().url(url).get().tag(SpendGuard.Mutation::class.java, SpendGuard.Mutation).build()
        val pays = type == MutationType.Melt || request.url.queryParameterNames.any { it.equals("pr", ignoreCase = true) }
        val replays = if (pays) 0 else mutationReplays
        var outcome = MutationClassifier.classify(type, execute(request, fresh = true))
        repeat(replays) {
            if (outcome !is MutationOutcome.Ambiguous) return outcome
            // A refused replay says nothing about the attempt before it, which may have landed: only a success settles that. Nor does a
            // replay with no route: only the first attempt may throw RouteRefused (nothing sent at all).
            val sent =
                try {
                    execute(request, fresh = true)
                } catch (e: RouteRefused) {
                    return MutationOutcome.Ambiguous("replay not sent: ${e.reason}")
                }
            outcome =
                when (val replay = MutationClassifier.classify(type, sent)) {
                    is MutationOutcome.Rejected -> MutationOutcome.Ambiguous("replay refused: ${replay.reason ?: replay.kind}")
                    is MutationOutcome.Ambiguous,
                    is MutationOutcome.Confirmed,
                    is MutationOutcome.Unverifiable -> replay
                }
        }
        return outcome
    }

    /** Registers [username] for a share (LUD-26 POST). The mint may hold it for an address fee ([RegistrationOutcome.AwaitingFee]). */
    public suspend fun register(host: String, username: String, cx1: String, sig: String): RegistrationOutcome =
        registration(Registration.register(host, username, cx1, sig))

    /** Moves [username] to another share without freeing it (LUD-26 PUT): `sig` by the key on file, `newsig` by the new share. */
    public suspend fun updateRegistration(host: String, username: String, cx1: String, sig: String, newsig: String): RegistrationOutcome =
        registration(Registration.update(host, username, cx1, sig, newsig))

    /** Frees [username] again (LUD-26 DELETE). [RegistrationOutcome.Registered] means the service accepted it. */
    public suspend fun unregister(host: String, username: String, sig: String): RegistrationOutcome =
        registration(Registration.unregister(host, username, sig))

    /** A read-only [request], retried once after a connection failure (see the class). */
    private suspend fun readOnce(request: Request): HttpResult =
        execute(request).let {
            if (it !is HttpResult.TransportFailure) return it
            dropConnections()
            execute(request, fresh = true)
        }

    private suspend fun registration(form: FormRequest): RegistrationOutcome =
        registration(Request.Builder().url(form.url).method(form.method, formBody(form.fields)).build())

    /**
     * Registration changes always go out on a fresh connection and are never retried. Only the mint's own answer decides, a 2xx `OK` or
     * `ERROR` as LUD-01 spells it; anything else (a captive portal's page, a proxy's 502, an empty 204) says nothing about whether the mint
     * took the change.
     */
    internal suspend fun registration(request: Request): RegistrationOutcome {
        val result =
            when (
                val sent =
                    try {
                        execute(request, fresh = true)
                    } catch (e: RouteRefused) {
                        // Nothing went out; Ambiguous sends the caller to a lookup, which says what the mint holds.
                        return RegistrationOutcome.Ambiguous(e.message ?: "no route")
                    }
            ) {
                is HttpResult.TransportFailure -> return RegistrationOutcome.Ambiguous(sent.message)
                is HttpResult.Response -> sent
            }
        if (result.status !in 200..299) return RegistrationOutcome.Ambiguous("HTTP ${result.status}")
        val r = LnurlResponse.parse(result.body)
        val status = r?.raw?.string("status")
        return when {
            r is LnurlResponse.Error && status == "ERROR" ->
                RegistrationOutcome.Rejected(RegistrationRejection.fromReason(r.reason), r.reason)
            r is LnurlResponse.Ok && status == "OK" ->
                r.raw.string("pr")?.let { RegistrationOutcome.AwaitingFee(it) } ?: RegistrationOutcome.Registered
            else -> RegistrationOutcome.Ambiguous("response confirms nothing (HTTP ${result.status})")
        }
    }

    private fun formBody(fields: List<Pair<String, String>>): RequestBody =
        FormBody.Builder().apply { fields.forEach { (k, v) -> add(k, v) } }.build()

    /** Sends [request] once on its route ([routes]): a [RouteRefused] is thrown before anything is sent. */
    private suspend fun execute(request: Request, fresh: Boolean = false): HttpResult =
        routes.withRoute(request.url.host) { route -> execute(request, clientFor(route, fresh)) }

    private suspend fun execute(request: Request, client: OkHttpClient): HttpResult =
        withContext(io) {
            val dropsBefore = drops.get()
            try {
                val attempt = request.newBuilder().tag(SentOnce.Attempt::class.java, SentOnce.Attempt()).build()
                client.newCall(attempt).execute().use { response -> HttpResult.Response(response.code, response.body.string()) }
            } catch (e: IOException) {
                HttpResult.TransportFailure(e.message ?: e.javaClass.simpleName)
            } finally {
                // Connections were dropped while this request was on its way: the one it used is back among the kept ones now.
                if (drops.get() != dropsBefore) http.connectionPool.evictAll()
            }
        }

    public companion object {
        public fun defaultHttpClient(): OkHttpClient =
            OkHttpClient.Builder()
                .retryOnConnectionFailure(false)
                .followRedirects(false)
                .followSslRedirects(false)
                .authenticator(Authenticator.NONE)
                .proxyAuthenticator(Authenticator.NONE)
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .build()
    }
}

public sealed interface RegistrationOutcome {
    public data object Registered : RegistrationOutcome

    /**
     * Accepted, but held until the address fee is paid (LUD-26): [invoice] is a BOLT-11 invoice for it. Until it settles, the mint
     * publishes nothing for the name; if it expires unpaid, the name is free again.
     */
    public data class AwaitingFee(val invoice: String) : RegistrationOutcome

    /** Refused, e.g. because the username is taken. */
    public data class Rejected(val kind: RegistrationRejection, val reason: String?) : RegistrationOutcome

    /** No answer from the mint itself: not known whether it took the change. Ask it (a lookup or a proof) before acting. */
    public data class Ambiguous(val cause: String) : RegistrationOutcome
}

/** Why a mint refused a registration, update or unregistration. */
public enum class RegistrationRejection {
    /** The name is registered, or held for an unpaid address fee (a POST never overwrites). */
    AlreadyRegistered,

    /** This share's key was accepted before, for any name: each share registers once. */
    Cx1AlreadyUsed,

    /** No such registration (a PUT or DELETE for a free name). */
    UnknownUser,

    /** A proof didn't verify: the name is not held by the key that signed. Not a reason the spec defines; lnurl-mint's wording. */
    InvalidSignature,
    RateLimited,
    Other;

    public companion object {
        public fun fromReason(reason: String?): RegistrationRejection {
            val r = reason?.trim()?.lowercase() ?: return Other
            return when {
                "already registered" in r -> AlreadyRegistered
                "cx1 already used" in r -> Cx1AlreadyUsed
                "unknown user" in r -> UnknownUser
                "signature" in r -> InvalidSignature
                "rate limited" in r -> RateLimited
                else -> Other
            }
        }
    }
}
