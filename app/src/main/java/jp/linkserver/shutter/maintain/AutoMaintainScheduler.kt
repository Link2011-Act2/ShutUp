package jp.linkserver.shutter.maintain

import android.content.Context
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.Operation
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit

internal class AutoMaintainScheduler(context: Context) {
    private val work = WorkManager.getInstance(context)
    private var last: Pair<Boolean, Operation>? = null

    @Synchronized fun reconcile(enabled: Boolean): Operation {
        last?.let { (requested, operation) ->
            if (requested == enabled) {
                val result = operation.result
                // Never wait on the UI thread. A failed or cancelled operation can be retried.
                if (!result.isDone || runCatching { result.get() }.isSuccess) return operation
            }
        }
        val operation = if (enabled) work.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.KEEP,
            PeriodicWorkRequestBuilder<AutoMaintainWorker>(1, TimeUnit.HOURS)
                .setInitialDelay(1, TimeUnit.HOURS).build())
        else work.cancelUniqueWork(WORK_NAME)
        last = enabled to operation
        return operation
    }
    companion object { const val WORK_NAME = "maintain-shutter-release" }
}
