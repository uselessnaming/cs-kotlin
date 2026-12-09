package thread_coroutine

import kotlin.coroutines.cancellation.CancellationException

class MyScope: MyJobSupport() {
    fun run(block: (MyScope) -> Int?): Result<Int?> {
        when(job.tryStart()) {
            MyJob.StartResult.ALREADY_STARTED -> throw IllegalStateException("this job is already started")
            MyJob.StartResult.STARTED -> {}
            MyJob.StartResult.CANCELLED -> return joinBlocking()
        }

        val result = runCatching { block(this) }
        finish(result)

        return joinBlocking()
    }

    fun isActive(): Boolean = job.isActive()

    fun ensureActive() {
        if (isActive()) return

        throw job.getCancelCause() ?: CancellationException()
    }

    override fun onCancelRequested(cause: CancellationException) {  }

    override fun onFinalized(outcome: Result<Int?>) {  }
}