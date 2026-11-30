package br.com.fieldcompanion.work

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** One request in the session's serial queue, either a single site or an entire Update all. */
class QueuedSiteDownloadWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val generation = inputData.getString(SiteDownloadWorker.KEY_SESSION_GENERATION) ?: return Result.failure()
        val queue = DownloadQueue.get(applicationContext)
        val sites = DownloadQueue.siteIds(tags)
        if (!queue.hasPendingSites(id, sites)) return Result.success()
        val host = applicationContext as? SiteDownloadHost ?: return Result.failure()
        if (!queue.transferLock.tryLock()) return Result.retry()
        try {
            return download(queue, host, generation, sites)
        } finally {
            queue.transferLock.unlock()
        }
    }

    private suspend fun download(
        queue: DownloadQueue,
        host: SiteDownloadHost,
        generation: String,
        sites: List<Long>,
    ): Result {
        val notifications = DownloadNotifications(applicationContext)
        val batch = DownloadQueue.BATCH_TAG in tags
        try {
            for ((index, siteId) in sites.withIndex()) {
                val attempt = queue.runSite(id, siteId) {
                    val position = if (batch) BatchPosition(index + 1, sites.size) else null
                    runForegroundDownload(host, siteId, generation) { progress ->
                        if (progress == null) queue.markStarted(id)
                        promoteDownload(notifications.foregroundInfo(siteId, progress, generation, id, position))
                    }
                }
                when (attempt) {
                    SiteDownloadAttempt.SessionUnavailable -> return Result.retry()
                    SiteDownloadAttempt.InvalidGeneration -> return Result.success()
                    is SiteDownloadAttempt.Finished, null -> Unit
                }
            }
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            // A session reload can cancel the transfer while WorkManager still owns the request.
            return Result.retry()
        }
        // The repository reports individual transfer errors. A failed or explicitly skipped site
        // must not fail a WorkManager prerequisite and discard unrelated requests behind it.
        return Result.success()
    }
}
