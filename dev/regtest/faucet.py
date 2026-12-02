"""Regtest faucet: pays a Lightning address or invoice from the stack's own Lightning node, or makes an invoice for
the wallet to pay, on request over HTTP.

It is `regtest.sh pay`, `regtest.sh invoice` and `regtest.sh note` for the app: a debug build in developer mode asks it (through
`adb reverse tcp:8110`), so receiving and sending can be tried without a terminal. Regtest only, no real funds; it
listens on 127.0.0.1 of the computer, like the mints.

    POST /pay?target=<name@localhost:8111 | lnbcrt…>&sats=<amount>
    200 {"paid_sats": 1000, "fee_sats": 0}   or   4xx/502 {"error": "…"}

    POST /invoice?sats=<amount>&host=<the wallet's mint, localhost:8111>
    200 {"invoice": "lnbcrt…"}   on the node that doesn't fund that mint, which couldn't pay its own invoice

    POST /note?sats=<amount>&host=<a mint, localhost:8112>
    200 {"link": "lnurlw://localhost:8112/w?k1=…&amount=…", "amount_msat": 999000}   a bearer note on that mint, to claim

    POST /withdraw?sats=<amount>
    200 {"link": "lnurlw://localhost:8110/withdraw/…", "amount_msat": 1000000}   a plain LUD-03 withdraw link of the faucet's own,
    no note and no mint (like LNbits or an ATM): the app receives it over Lightning into one of its mints. Used once, it pays
    from user-lnd (or mint-lnd for an invoice of user-lnd's) through GET /withdraw/<k1> and its callback.

Python standard library only; it runs in the mint image, with both LND volumes mounted read-only.
"""
import hashlib
import json
import secrets
import ssl
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

PORT = 8110
# How the app names the mints (BASE_URL, over adb reverse) and where they are inside the stack.
# The Tor-only mint (mint4) by its onion name, as the app knows it (tor/hs/hostname); reached here inside the stack.
MINT4 = "hlun33ze4ddxdltw3vtovzgi3hrr4fkwgq6wjbsz7atf2i3wn4qlabid.onion"
MINTS = {
    "localhost:8111": "http://mint:8111",
    "localhost:8112": "http://mint2:8112",
    "localhost:8113": "http://mint3:8113",
    MINT4: "http://mint4:80",
}
MAX_SATS = 1_000_000
# How the app reaches the faucet (adb reverse), for the withdraw links it hands out.
PUBLIC = f"localhost:{PORT}"
# Withdraw links handed out and not used yet: k1 -> what they pay, in msat. Gone on a restart, like the links.
WITHDRAWS = {}
WITHDRAWS_LOCK = threading.Lock()


class Node:
    """An LND node's REST API, with its admin macaroon and TLS certificate from the shared volume."""

    def __init__(self, name):
        self.url = f"https://{name}:8080"
        self.dir = f"/{name}"
        self._macaroon = None

    def call(self, method, path, body=None):
        with self._open(method, path, body) as response:
            return json.load(response)

    def stream(self, method, path, body=None):
        """The JSON objects of a streaming call, one per line, as they come."""
        with self._open(method, path, body) as response:
            for line in response:
                if line.strip():
                    yield json.loads(line)

    def _open(self, method, path, body):
        if self._macaroon is None:
            with open(f"{self.dir}/data/chain/bitcoin/regtest/admin.macaroon", "rb") as f:
                self._macaroon = f.read().hex()
        request = urllib.request.Request(
            self.url + path, method=method, data=None if body is None else json.dumps(body).encode(),
            headers={"Grpc-Metadata-macaroon": self._macaroon, "Content-Type": "application/json"},
        )
        context = ssl.create_default_context(cafile=f"{self.dir}/tls.cert")
        return urllib.request.urlopen(request, context=context, timeout=90)


USER = Node("user-lnd")
MINT = Node("mint-lnd")


class Refused(Exception):
    """The request can't be served; the message says why."""

    def __init__(self, message, status=400):
        super().__init__(message)
        self.status = status


def get_json(url):
    try:
        with urllib.request.urlopen(url, timeout=20) as response:
            return json.load(response)
    except urllib.error.HTTPError as e:
        return json.load(e)


def inside(url):
    """[url] as the mint published it (localhost:811x, or mint4's onion name), rewritten to reach that mint from inside the stack."""
    for public, internal in MINTS.items():
        if url.startswith(f"http://{public}"):
            return internal + url[len(f"http://{public}"):]
    return url


def invoice_for(target, sats):
    """The invoice to pay: [target] itself, or one fetched from the Lightning address [target] for [sats]."""
    if target.lower().startswith("lnbcrt"):
        return target
    name, _, host = target.partition("@")
    if not name or host not in MINTS:
        raise Refused(f"not a regtest address or invoice: {target}")
    pay = get_json(f"{MINTS[host]}/.well-known/lnurlp/{urllib.parse.quote(name)}")
    if pay.get("status") == "ERROR":
        raise Refused(f"the mint says: {pay.get('reason')}")
    msat = sats * 1000
    if not pay.get("minSendable", 0) <= msat <= pay.get("maxSendable", 0):
        raise Refused(f"amount must be between {pay.get('minSendable', 0) // 1000} and {pay.get('maxSendable', 0) // 1000} sats")
    callback = inside(pay["callback"])
    response = get_json(callback + ("&" if "?" in callback else "?") + f"amount={msat}")
    if response.get("status") == "ERROR":
        raise Refused(f"the mint says: {response.get('reason')}")
    return response["pr"]


def connect(node, peer):
    """Connects [node] to [peer] by container name. After a restart the containers may have new addresses and LND keeps
    dialling the old ones, which leaves the channel inactive; this mends that. Already connected is fine."""
    pubkey = peer.call("GET", "/v1/getinfo")["identity_pubkey"]
    try:
        node.call("POST", "/v1/peers", {"addr": {"pubkey": pubkey, "host": f"{peer.url.split('//')[1].split(':')[0]}:9735"}, "timeout": 10})
    except urllib.error.HTTPError:
        pass  # already connected
    for _ in range(20):
        channels = node.call("GET", "/v1/channels")["channels"]
        if any(c.get("active") for c in channels if c.get("remote_pubkey") == pubkey):
            return
        time.sleep(0.5)


def funding_node(host):
    """The node behind the mint at [host]: fixed for the first, second and fourth; the third signs with its node's identity key."""
    if host == "localhost:8112":
        return USER
    if host == "localhost:8113":
        key = get_json(f"{MINTS[host]}/.well-known/lnurlw/_").get("mintPubkey")
        return USER if key == USER.call("GET", "/v1/getinfo")["identity_pubkey"] else MINT
    return MINT


def invoice(sats, host):
    """A fresh invoice for [sats] on the node that isn't [host]'s, reachable over the stack's one channel."""
    if host not in MINTS:
        raise Refused(f"not a regtest mint: {host}")
    node = USER if funding_node(host) is MINT else MINT
    connect(USER, MINT)
    return {"invoice": node.call("POST", "/v1/invoices", {"value": str(sats), "memo": "White Wallet faucet"})["payment_request"]}


def pay(request):
    """Pays the invoice [request] from user-lnd, or from mint-lnd if it is user-lnd's own (mint2's), as `regtest.sh pay` does."""
    destination = USER.call("GET", f"/v1/payreq/{request}")["destination"]
    payer = MINT if destination == USER.call("GET", "/v1/getinfo")["identity_pubkey"] else USER
    connect(USER, MINT)
    # The router streams the payment's states; the last one says how it ended.
    for update in payer.stream("POST", "/v2/router/send", {"payment_request": request, "timeout_seconds": 60, "fee_limit_sat": 1000}):
        payment = update.get("result", {})
        if payment.get("status") == "SUCCEEDED":
            return {"paid_sats": int(payment.get("value_sat", 0)), "fee_sats": int(payment.get("fee_sat", 0))}
        if payment.get("status") == "FAILED":
            raise Refused(f"payment failed: {payment.get('failure_reason')}", 502)
        if "error" in update:
            raise Refused(f"payment failed: {update['error'].get('message')}", 502)
    raise Refused("payment did not finish", 502)


def note(sats, host):
    """A bearer note for [sats] on the mint at [host], as `regtest.sh note` makes one: its link, and what it is worth
    after the mint's fee."""
    if host not in MINTS:
        raise Refused(f"not a regtest mint: {host}")
    pay_info = get_json(f"{MINTS[host]}/.well-known/lnurlp/_")
    msat = sats * 1000
    if not pay_info.get("minSendable", 0) <= msat <= pay_info.get("maxSendable", 0):
        raise Refused(f"amount must be between {pay_info.get('minSendable', 0) // 1000} and {pay_info.get('maxSendable', 0) // 1000} sats")
    # LUD-25: the comment is sha256(secret); the mint keys the note by it and never sees the secret.
    secret = secrets.token_hex(32)
    h = hashlib.sha256(bytes.fromhex(secret)).hexdigest()
    response = get_json(f"{inside(pay_info['callback'])}?amount={msat}&comment={h}")
    if response.get("status") == "ERROR":
        raise Refused(f"the mint says: {response.get('reason')}")
    pay(response["pr"])
    # What the note is worth comes from the mint, asked by the hash; it may take a moment to settle.
    withdraw = pay_info["withdrawLink"]
    for _ in range(30):
        info = get_json(f"{inside(withdraw)}?p={h}")
        if info.get("tag") == "withdrawRequest" and info.get("maxWithdrawable"):
            amount = int(info["maxWithdrawable"])
            return {"link": f"{withdraw.replace('http://', 'lnurlw://', 1)}?k1={secret}&amount={amount}", "amount_msat": amount}
        time.sleep(0.5)
    raise Refused("the mint did not issue the note", 502)


def withdraw_link(sats):
    """A plain withdraw link for [sats], not a note: its k1 is the faucet's own token, never shaped like a note's spend."""
    k1 = secrets.token_urlsafe(24)
    with WITHDRAWS_LOCK:
        WITHDRAWS[k1] = sats * 1000
    return {"link": f"lnurlw://{PUBLIC}/withdraw/{k1}", "amount_msat": sats * 1000}


def withdraw_request(k1):
    """LUD-03's first answer for the link with [k1]: what it pays, and where to send the invoice."""
    with WITHDRAWS_LOCK:
        msat = WITHDRAWS.get(k1)
    if msat is None:
        return {"status": "ERROR", "reason": "unknown or used withdraw link"}
    return {
        "tag": "withdrawRequest",
        "callback": f"http://{PUBLIC}/withdraw/callback",
        "k1": k1,
        "minWithdrawable": 1000,
        "maxWithdrawable": msat,
        "defaultDescription": "White Wallet regtest withdraw link",
    }


def withdraw_callback(k1, request):
    """LUD-03's callback: the invoice [request] for the link with [k1] is paid, once, after the answer (as services do)."""
    with WITHDRAWS_LOCK:
        msat = WITHDRAWS.get(k1)
        if msat is None:
            return {"status": "ERROR", "reason": "unknown or used withdraw link"}
        try:
            asked = int(USER.call("GET", f"/v1/payreq/{request}").get("num_msat", 0))
        except (urllib.error.HTTPError, OSError, ValueError):
            return {"status": "ERROR", "reason": "not an invoice"}
        if not 1000 <= asked <= msat:
            return {"status": "ERROR", "reason": f"the invoice must be for 1 to {msat // 1000} sats"}
        del WITHDRAWS[k1]

    def settle():
        try:
            pay(request)
        except (Refused, urllib.error.HTTPError, OSError) as e:
            print(f"withdraw link payment failed: {e}", flush=True)

    threading.Thread(target=settle, daemon=True).start()
    return {"status": "OK"}


class Handler(BaseHTTPRequestHandler):
    def do_GET(self):
        """The withdraw links' LUD-03 requests, as the app makes them."""
        url = urllib.parse.urlparse(self.path)
        query = urllib.parse.parse_qs(url.query)
        if url.path == "/withdraw/callback":
            self.reply(200, withdraw_callback(query.get("k1", [""])[0], query.get("pr", [""])[0]))
        elif url.path.startswith("/withdraw/"):
            self.reply(200, withdraw_request(url.path.removeprefix("/withdraw/")))
        else:
            self.reply(404, {"status": "ERROR", "reason": "not found"})

    def do_POST(self):
        url = urllib.parse.urlparse(self.path)
        query = urllib.parse.parse_qs(url.query)
        try:
            sats = int(query.get("sats", ["1000"])[0])
            if not 0 < sats <= MAX_SATS:
                raise Refused(f"sats must be between 1 and {MAX_SATS}")
            if url.path == "/pay":
                target = query.get("target", [""])[0].removeprefix("lightning:").removeprefix("LIGHTNING:")
                self.reply(200, pay(invoice_for(target, sats)))
            elif url.path == "/invoice":
                self.reply(200, invoice(sats, query.get("host", [""])[0]))
            elif url.path == "/note":
                self.reply(200, note(sats, query.get("host", [""])[0]))
            elif url.path == "/withdraw":
                self.reply(200, withdraw_link(sats))
            else:
                raise Refused(
                    "unknown path; POST /pay?target=…&sats=…, /invoice?sats=…&host=…, /note?sats=…&host=… or /withdraw?sats=…", 404
                )
        except Refused as e:
            self.reply(e.status, {"error": str(e)})
        except (ValueError, KeyError, OSError) as e:
            self.reply(502, {"error": f"{type(e).__name__}: {e}"})

    def reply(self, status, body):
        data = json.dumps(body).encode()
        self.send_response(status)
        self.send_header("Content-Type", "application/json")
        self.send_header("Content-Length", str(len(data)))
        self.end_headers()
        self.wfile.write(data)


if __name__ == "__main__":
    print(f"regtest faucet on :{PORT}", flush=True)
    ThreadingHTTPServer(("0.0.0.0", PORT), Handler).serve_forever()
