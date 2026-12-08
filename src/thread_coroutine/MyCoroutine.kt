package thread_coroutine

import thread_coroutine.MyJob.AttachResult
import thread_coroutine.MyJob.StartResult
import java.util.concurrent.CountDownLatch
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.cancellation.CancellationException

class MyCoroutine(
    private val dispatcher: MyDispatcher,
    private val completion: Continuation<Int?>,
    private val awaitValue: (Continuation<Int?>) -> Unit
) : Continuation<Int?>, ChildJob {
    override val context: CoroutineContext = completion.context

    private val job = MyJob()
    private val continuation = DispatchedContinuation(delegate = this, dispatcher = dispatcher)

    private var label = START
    private var a: Int = 0
    private var y: Int = 0

    fun start() {
        when(job.tryStart()) {
            StartResult.ALREADY_STARTED -> throw IllegalStateException("already started")
            StartResult.CANCELLED -> throw CancellationException("coroutine is already cancelled")
            StartResult.STARTED -> continuation.resumeWith(Result.success(null))
        }
}

    fun resume(value: Int) {
        continuation.resumeWith(Result.success(value))
    }

    override fun resumeWith(result: Result<Int?>) {
        if (job.isCancelRequested()) {
            if (result.isSuccess || label >= DONE) return
        }

        if (label >= DONE) throw IllegalStateException("Coroutine is already done")

        if (result.isFailure) {
            label = DONE
            finish(Result.failure(result.exceptionOrNull()!!))
            return
        }

        val value = result.getOrThrow()

        if (label == START && value != null) throw IllegalStateException("Coroutine is not started")
        if (label != START && value == null) throw IllegalStateException("Coroutine is already started")

        var res: Int? = null

        try {
            when (label) {
                START -> {
                    a = 10
                    println("구간1: a=$a")
                    label = 1
                    awaitValue(continuation)
                }

                1 -> {
                    y = value!!
                    println("구간2: y=$y")
                    label = 2
                    awaitValue(continuation)
                }

                2 -> {
                    val z = a + y + value!!
                    println("구간3: z=$z")
                    label = DONE
                    res = z
                }

                else -> {
                    throw IllegalStateException("label value is not available")
                }
            }
        } catch (e: Throwable) {
            label = DONE
            finish(Result.failure(e))
            return
        }

        if (res != null) {
            finish(Result.success(res))
        }
    }

    private fun finish(result: Result<Int?>) {
        when (val completeStep = job.complete(result)) {
            is MyJob.CompleteStep.Finalized -> {
                notifyCompletion(completeStep.result)
            }
            is MyJob.CompleteStep.CancelChildren -> {
                cancelChildrenThen(completeStep.children) {}
            }
            MyJob.CompleteStep.WaitChildren -> {
                /** NOTHING **/
            }
        }
    }

    override fun join(waiter: Continuation<Int?>) {
        val finished: Result<Int?>? = job.tryRegister(waiter)

        if (finished != null) waiter.resumeWith(finished)
    }

    fun joinBlocking(): Result<Int?> {
        val latch = CountDownLatch(1)
        var holder: Result<Int?>? = null
        val waiter = Continuation<Int?>(EmptyCoroutineContext) { res ->
            holder = res
            latch.countDown()
        }
        join(waiter)
        latch.await()

        return holder!!
    }

    override fun cancel() {
        cancelWith(CancellationException())
    }

    private fun cancelWith(cause: CancellationException, failure: Throwable? = null) {
        when (val cancelResult = job.tryCancel(cause, failure)) {
            is MyJob.CancelResult.Requested -> {
                cancelChildrenThen(cancelResult.children) {
                    continuation.resumeWith(Result.failure(job.getCancelCause()!!))
                }
            }
            is MyJob.CancelResult.FinishNow -> {
                cancelChildrenThen(cancelResult.children) {
                    finish(Result.failure(job.getCancelCause()!!))
                }
            }
            is MyJob.CancelResult.ChildrenOnly -> {
                cancelChildrenThen(cancelResult.children) { }
            }
            MyJob.CancelResult.Ignored -> { /** 무시되면 그냥 넘어간다 ***/ }
        }
    }

    private fun cancelChildrenThen(children: List<ChildJob>, action: () -> Unit) {
        val childrenThrowable = requestChildrenCancel(children)
        var parentThrowable: Throwable? = null

        try {
            action()
        } catch (e: Throwable) {
            parentThrowable = e
        }

        if (parentThrowable != null) {
            if (childrenThrowable != null) {
                parentThrowable.addSuppressed(childrenThrowable)
            }
            throw parentThrowable
        }
        if (childrenThrowable != null) {
            throw childrenThrowable
        }
    }

    private fun requestChildrenCancel(children: List<ChildJob>): Throwable? {
        var first: Throwable? = null
        fun record(e: Throwable) {
            if (first == null) first = e
            else first.addSuppressed(e)
        }

        for (child in children) {
            try {
                child.cancel()
            } catch (e: Throwable) {
                record(e)
            }
        }

        return first
    }

    fun attachChild(child: ChildJob): AttachResult {
        val attachResult = job.attach(child)
        when (attachResult) {
            AttachResult.ATTACHED -> { watchChild(child) }
            AttachResult.PARENT_CANCELLED, AttachResult.PARENT_COMPLETED -> { child.cancel() }
        }
        return attachResult
    }

    private fun watchChild(child: MyCoroutine) {
        val waiter = Continuation<Int?>(EmptyCoroutineContext) { res ->
            onChildFinished(child, res)
        }
        child.join(waiter)
    }

    private fun onChildFinished(child: MyCoroutine, result: Result<Int?>) {
        var throwable: Throwable? = null

        try {
            if (result.isFailure) {
                val e = result.exceptionOrNull()!!
                cancelByChildFailure(e)
            }
        } catch (e: Throwable) {
            throwable = e
        }

        val done = job.detach(child)

        try {
            if (done != null) notifyCompletion(done)
        } catch (e: Throwable) {
            if (throwable != null) e.addSuppressed(throwable)
            throwable = e
        }

        if (throwable != null) throw throwable
    }

    private fun notifyCompletion(done: MyJob.CompleteResult) {
        var first: Throwable? = null
        fun record(e: Throwable) {
            if (first == null) first = e
            else first.addSuppressed(e)
        }

        val outcome = done.outcome
        try {
            completion.resumeWith(outcome)
        } catch (e: Throwable) {
            record(e)
        }

        done.waiters.forEach { waiter ->
            try {
                waiter.resumeWith(outcome)
            } catch (e: Throwable) {
                record(e)
            }
        }

        if (first != null) throw first
    }

    fun childCountProbe(): Int {
        return job.countChildrenProbe()
    }

    private fun cancelByChildFailure(e: Throwable) {
        if (e is CancellationException) return

        cancelWith(CancellationException(e), e)
    }

    // for test
    fun causeProbe() = job.getCancelCause()

    companion object {
        const val DONE = 3
        const val START = 0
    }
}