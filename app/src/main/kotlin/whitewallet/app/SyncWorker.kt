package whitewallet.app

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import kotlin.coroutines.cancellation.CancellationException
import whitewallet.core.tor.TorLifecycle
import whitewallet.core.wallet.Wallet

/**
 * Background sync (brief §5 "Sync"): every 15 minutes or more, with a network, the same refresh as pull-to-refresh: reconcile the journal
 * (pending payments, moves, claims), scan the address keys for new payments, settle sent notes, apply the note policies. Runs in the app's
 * process, so it shares the wallet's lock with the UI.
 */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    @EntryPoint
    @InstallIn(SingletonComponent::class)
    interface Deps {
        fun wallet(): Wallet

        fun tor(): TorLifecycle
    }

    override suspend fun doWork(): Result {
        val deps = EntryPointAccessors.fromApplication(applicationContext, Deps::class.java)
        val wallet = deps.wallet()
        if (!wallet.isSetUp()) return Result.success()
        return sync(deps.tor()) { wallet.refresh() }
    }

    companion object {
        private const val NAME = "sync"
        internal const val ONCE = "sync-once"

        /** Every `sync.background` (brand). UPDATE, not KEEP: an update that changes the interval takes effect, without a fresh start. */
        fun schedule(context: Context) {
            val request =
                PeriodicWorkRequestBuilder<SyncWorker>(BuildConfig.SYNC_BACKGROUND_MILLIS, TimeUnit.MILLISECONDS)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .build()
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
        }

        /**
         * One sync as soon as the device has a network: a received note is waiting for its mint. Asked again while one is waiting, it stays
         * the one.
         */
        fun scheduleOnce(context: Context) {
            val request =
                OneTimeWorkRequestBuilder<SyncWorker>()
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .build()
            WorkManager.getInstance(context).enqueueUniqueWork(ONCE, ExistingWorkPolicy.KEEP, request)
        }
    }
}

/**
 * One background [refresh], holding Tor for all of it: a refresh that needs Tor starts it, and it stops a grace period after. Whatever
 * stops a refresh (offline, a mint down, Tor that didn't start, a pinned key that changed), the next period tries again; the UI shows the
 * details.
 */
@Suppress("TooGenericExceptionCaught")
internal suspend fun sync(tor: TorLifecycle, refresh: suspend () -> Unit): ListenableWorker.Result =
    tor.hold().use {
        try {
            refresh()
            ListenableWorker.Result.success()
        } catch (e: CancellationException) {
            // WorkManager stopped the work: it runs again on its own.
            throw e
        } catch (e: Exception) {
            ListenableWorker.Result.retry()
        }
    }
