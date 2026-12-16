package thread_coroutine

import thread_coroutine.MyJob.AttachResult
import thread_coroutine.MyJob.CancelResult
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.cancellation.CancellationException

@OptIn(ExperimentalAtomicApi::class)
abstract class MyJobSupport : ParentJob, ChildJob {
    protected val job = MyJob()
    protected var parentJob: AtomicReference<ParentJob?> = AtomicReference(null)

    override fun attachChild(child: ChildJob): AttachResult {
        child.setParent(this)

        val attachResult = job.attach(child)
        when (attachResult) {
            AttachResult.ATTACHED -> {
                watchChild(child)
            }

            AttachResult.PARENT_CANCELLED, AttachResult.PARENT_COMPLETED -> {
                child.setParent(null)
                child.cancel()
            }
        }
        return attachResult
    }

    override fun childCancelled(cause: Throwable) {
        cancelByChildFailure(cause)
    }

    override fun setParent(parent: ParentJob?) {
        if (parent == null) parentJob.store(null)
        else if (!parentJob.compareAndSet(null, parent)) throw IllegalStateException("parent job is already set")
    }

    private fun watchChild(child: ChildJob) {
        val waiter = Continuation<Int?>(EmptyCoroutineContext) { res ->
            onChildFinished(child, res)
        }
        child.join(waiter)
    }

    private fun onChildFinished(child: ChildJob, result: Result<Int?>) {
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

    private fun cancelByChildFailure(e: Throwable) {
        if (e is CancellationException) return

        cancelWith(CancellationException(e), e)
    }

    override fun cancel() {
        cancelWith(CancellationException())
    }

    protected fun cancelWith(cause: CancellationException, failure: Throwable? = null) {
        val (children, tail) = when (val cancelResult = job.tryCancel(cause, failure)) {
            is CancelResult.Requested -> cancelResult.children to {
                runAll(
                    { cancelResult.handler?.invoke(cause) },
                    { onCancelRequested(job.getCancelCause()!!) }
                )
            }
            is CancelResult.FinishNow -> cancelResult.children to { finish(Result.failure(job.getCancelCause()!!)) }
            is CancelResult.ChildrenOnly -> cancelResult.children to { }
            CancelResult.Ignored -> return
        }

        runAll(
            { if (failure != null) notifyParent(failure) },
            { cancelChildrenThen(children, tail) }
        )
    }

    protected fun finish(result: Result<Int?>) {
        when (val completeStep = job.complete(result)) {
            is MyJob.CompleteStep.Finalized -> {
                notifyCompletion(completeStep.result)
            }

            is MyJob.CompleteStep.CancelChildren -> {
                runAll(
                    { notifyParent(result.exceptionOrNull()!!) },
                    { cancelChildrenThen(completeStep.children) {} }
                )
            }

            MyJob.CompleteStep.WaitChildren -> {
                /** NOTHING **/
            }
        }
    }

    private fun notifyParent(failure: Throwable) {
        parentJob.load()?.childCancelled(failure)
    }

    private fun runAll(vararg steps: () -> Unit) {
        var exception: Throwable? = null

        for (step in steps) {
            try {
                step()
            } catch (e: Throwable) {
                if (exception == null) exception = e
                else exception.addSuppressed(e)
            }
        }

        if (exception != null) throw exception
    }

    override fun join(waiter: Continuation<Int?>) {
        val finished: Result<Int?>? = job.tryRegister(waiter)

        if (finished != null) waiter.resumeWith(finished)
    }

    fun joinBlocking(): Result<Int?> {
        val latch = CountDownLatch(1)
        var holder: Result<Int?>? = null
        val waiter = Continuation(EmptyCoroutineContext) { res ->
            holder = res
            latch.countDown()
        }
        join(waiter)
        latch.await()

        return holder!!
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

    private fun notifyCompletion(done: MyJob.CompleteResult) {
        var first: Throwable? = null
        fun record(e: Throwable) {
            if (first == null) first = e
            else first.addSuppressed(e)
        }

        val outcome = done.outcome
        try {
            onFinalized(outcome)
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

    protected abstract fun onCancelRequested(cause: CancellationException)

    protected abstract fun onFinalized(outcome: Result<Int?>)
}