package app.lawnchair.search.algorithms

import android.util.Log
import com.android.launcher3.LauncherModel
import com.android.launcher3.model.AllAppsList
import com.android.launcher3.util.Executors.MODEL_EXECUTOR
import kotlin.coroutines.coroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

private const val TAG = "ModelLoadedExtensions"

/**
 * Maximum number of retries when [LauncherModel.enqueueModelUpdateTask] drops a task because
 * the model is currently unloaded (~2s total with [MODEL_LOAD_RETRY_DELAY_MS]).
 *
 * Waiting in a busy [MODEL_EXECUTOR] queue does not consume retries; only confirmed drops
 * caused by an unloaded model do.
 */
private const val MODEL_LOAD_MAX_RETRIES = 20

/** Delay between enqueue attempts after an unloaded-model drop. */
private const val MODEL_LOAD_RETRY_DELAY_MS = 100L

/**
 * Suspends until [LauncherModel] is loaded and runs [transform] on [MODEL_EXECUTOR] with the
 * loaded [AllAppsList], returning its result (or `null` if the model remains unloaded past
 * [MODEL_LOAD_MAX_RETRIES] confirmed drop attempts).
 *
 * Unlike a fixed timeout around [LauncherModel.enqueueModelUpdateTask], this queues a FIFO
 * sentinel runnable on [MODEL_EXECUTOR] immediately after the model update task:
 * - While [MODEL_EXECUTOR] is busy executing earlier work, this suspends cleanly without
 *   queuing duplicate tasks or discarding the search prematurely, and cancels immediately when
 *   the caller's coroutine is cancelled.
 * - If [LauncherModel.enqueueModelUpdateTask] silently dropped the task because the model was
 *   unloaded at execution time, the sentinel completes without [transform] having run,
 *   triggering a bounded retry after [MODEL_LOAD_RETRY_DELAY_MS].
 */
internal suspend fun <T> LauncherModel.awaitLoadedApps(
    transform: (AllAppsList) -> T,
): T? {
    val job = coroutineContext[Job]
    repeat(MODEL_LOAD_MAX_RETRIES) { attempt ->
        coroutineContext.ensureActive()

        val result = CompletableDeferred<T>()
        val attemptFinished = CompletableDeferred<Unit>()

        enqueueModelUpdateTask { _, _, apps ->
            if (job?.isActive != false && !result.isCompleted) {
                try {
                    result.complete(transform(apps))
                } catch (t: Throwable) {
                    result.completeExceptionally(t)
                }
            }
        }
        // MODEL_EXECUTOR is a single-threaded FIFO LooperExecutor, so this sentinel cannot run
        // until after the task enqueued above has either executed or been dropped.
        MODEL_EXECUTOR.execute {
            attemptFinished.complete(Unit)
        }

        attemptFinished.await()
        coroutineContext.ensureActive()

        if (result.isCompleted) {
            return result.await()
        }

        if (attempt + 1 < MODEL_LOAD_MAX_RETRIES) {
            delay(MODEL_LOAD_RETRY_DELAY_MS)
        }
    }
    Log.w(TAG, "Model did not load in time; search results were not produced.")
    return null
}
