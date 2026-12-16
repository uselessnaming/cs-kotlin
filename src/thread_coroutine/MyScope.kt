package thread_coroutine

import thread_coroutine.MyJob.AttachResult
import thread_coroutine.continuation.MyCancellableContinuation
import thread_coroutine.dispatcher.MyDispatcher
import thread_coroutine.dispatcher.MyDispatchers
import thread_coroutine.exception.MyDispatcherClosedException
import thread_coroutine.job.MyDeferred
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.cancellation.CancellationException

class MyScope(private val dispatcher: MyDispatcher = MyDispatchers.DefaultDispatcher): MyJobSupport() {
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

    fun launch(dispatcher: MyDispatcher = this.dispatcher, awaitValue: (MyCancellableContinuation) -> Unit): MyCoroutine {
        return startChild(dispatcher, awaitValue)
    }

    fun async(dispatcher: MyDispatcher = this.dispatcher, awaitValue: (MyCancellableContinuation) -> Unit): MyDeferred {
        return startChild(dispatcher, awaitValue)
    }

    private fun startChild(dispatcher: MyDispatcher = this.dispatcher, awaitValue: (MyCancellableContinuation) -> Unit): MyCoroutine {
        val continuation = object: Continuation<Int?> {
            override val context: CoroutineContext = EmptyCoroutineContext

            override fun resumeWith(result: Result<Int?>) {}
        }

        val coroutine = MyCoroutine(dispatcher, continuation, awaitValue)

        if (AttachResult.ATTACHED == attachChild(coroutine)) {
            try {
                coroutine.start()
            } catch (e: MyDispatcherClosedException) {
                println(e)
            }
        }

        return coroutine
    }

    fun isActive(): Boolean = job.isActive()

    fun ensureActive() {
        if (isActive()) return

        throw job.getCancelCause() ?: CancellationException()
    }

    override fun onCancelRequested(cause: CancellationException) {  }

    override fun onFinalized(outcome: Result<Int?>) {  }
}