@file:OptIn(ExperimentalCoroutinesApi::class)

package whitewallet.core.wallet

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain

/**
 * Tests only: Dispatchers.Main for a view model test, on [dispatcher] (a test dispatcher unless one is given). [reset] stops the jobs it is
 * given (the screens' scopes) and waits for them to end before Main goes: cancelling alone doesn't wait, and a request still on its way
 * would come back to a Main that is gone, failing a test that runs later in the same JVM.
 */
class TestMain(private val dispatcher: CoroutineDispatcher = StandardTestDispatcher()) {

    fun set() = Dispatchers.setMain(dispatcher)

    fun reset(jobs: List<Job>) {
        val all = jobs.toList()
        all.forEach { it.cancel() }
        val until = System.nanoTime() + WAIT_NANOS
        while (all.any { !it.isCompleted } && System.nanoTime() < until) {
            (dispatcher as? TestDispatcher)?.scheduler?.advanceUntilIdle()
            Thread.sleep(5)
        }
        Dispatchers.resetMain()
    }

    private companion object {
        const val WAIT_NANOS = 10_000_000_000L
    }
}
