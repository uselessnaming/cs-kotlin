package thread_coroutine

import thread_coroutine.MyJob.StartResult
import thread_coroutine.continuation.DispatchedContinuation
import thread_coroutine.continuation.MyCancellableContinuation
import thread_coroutine.dispatcher.MyDispatcher
import thread_coroutine.dispatcher.MyDispatcherRejectionListener
import thread_coroutine.exception.MyDispatcherClosedException
import thread_coroutine.job.MyDeferred
import thread_coroutine.utils.runAll
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException

class MyCoroutine(
    private val dispatcher: MyDispatcher,
    private val completion: Continuation<Int?>,
    private val awaitValue: (MyCancellableContinuation) -> Unit
) : Continuation<Int?>, MyJobSupport(), MyDeferred {
    override val context: CoroutineContext = completion.context

    private val listener = object: MyDispatcherRejectionListener {
        override fun onDispatchRejected(cause: MyDispatcherClosedException) {
            cancelWith(CancellationException("dispatcher is closed", cause))
        }
    }
    private val continuation = DispatchedContinuation(delegate = this, dispatcher = dispatcher, listener = listener)

    private val cancellationContinuation = object: MyCancellableContinuation, Continuation<Int?> by continuation {
        override fun invokeOnCancellation(handler: (CancellationException) -> Unit) {
            when(val registerHandlerResult = job.registerCancelHandler(handler)) {
                MyJob.RegisterHandlerResult.Registered -> {}
                is MyJob.RegisterHandlerResult.AlreadyCancelled -> { handler(registerHandlerResult.cause) }
                MyJob.RegisterHandlerResult.Ignored -> {}
            }
        }
    }

    private val lock = ReentrantLock()

    private var label = START
    private var a: Int = 0
    private var y: Int = 0

    fun start() {
        when(job.tryStart()) {
            StartResult.ALREADY_STARTED -> throw IllegalStateException("already started")
            StartResult.CANCELLED -> { }
            StartResult.STARTED -> {
                try {
                    dispatcher.dispatch { resumeWith(Result.success(null)) }
                } catch (e: MyDispatcherClosedException) {
                    runAll(
                        { listener.onDispatchRejected(e) },
                        { throw MyDispatcherClosedException("dispatcher is closed") }
                    )
                }
            }
        }
}

    fun resume(value: Int) {
        continuation.resumeWith(Result.success(value))
    }

    override fun resumeWith(result: Result<Int?>) {
        var outcome: Result<Int?>? = null

        lock.withLock {
            if (job.isCancelRequested()) {
                if (result.isSuccess || label >= DONE) return
            }

            if (label >= DONE) throw IllegalStateException("Coroutine is already done")

            if (result.isFailure) {
                label = DONE
                outcome = Result.failure(result.exceptionOrNull()!!)
                return@withLock
            }

            val value = result.getOrThrow()

            if (label == START && value != null) throw IllegalStateException("Coroutine is not started")
            if (label != START && value == null) throw IllegalStateException("Coroutine is already started")

            var res: Int? = null

            job.clearCancelHandler()

            try {
                when (label) {
                    START -> {
                        a = 10
                        println("구간1: a=$a")
                        label = 1
                        awaitValue(cancellationContinuation)
                    }

                    1 -> {
                        y = value!!
                        println("구간2: y=$y")
                        label = 2
                        awaitValue(cancellationContinuation)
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
                outcome = Result.failure(e)
                return@withLock
            }

            if (res != null) {
                outcome = Result.success(res)
            }
        }

        outcome?.let { finish(it) }
    }

    override fun onCancelRequested(cause: CancellationException) {
        continuation.resumeWith(Result.failure(cause))
    }

    override fun onFinalized(outcome: Result<Int?>) {
        completion.resumeWith(outcome)
    }

    fun childCountProbe(): Int {
        return job.countChildrenProbe()
    }

    override fun await(waiter: Continuation<Int?>) {
        val finished: Result<Int?>? = job.tryRegister(waiter)

        if (finished != null) waiter.resumeWith(finished)
    }

    override fun awaitBlocking(): Int? {
        val result = joinBlocking()

        return result.getOrThrow()
    }

    // for test
    fun causeProbe() = job.getCancelCause()

    companion object {
        const val DONE = 3
        const val START = 0
    }
}