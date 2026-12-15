package thread_coroutine

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.coroutines.Continuation
import kotlin.coroutines.cancellation.CancellationException

class MyJob {
    private var state = State.NEW
    private var outcome: Result<Int?>? = null
    private val children: LinkedHashSet<ChildJob> = linkedSetOf()
    private var handler: ((CancellationException) -> Unit)? = null

    private val waitingQueue = ArrayDeque<Continuation<Int?>>()
    private val lock = ReentrantLock()

    private var cancelCause: CancellationException? = null

    fun tryStart(): StartResult {
        return lock.withLock {
            when (state) {
                State.NEW -> {
                    state = State.ACTIVE
                    StartResult.STARTED
                }

                State.ACTIVE, State.COMPLETED, State.COMPLETING -> {
                    StartResult.ALREADY_STARTED
                }

                State.CANCELLED, State.CANCELLING -> {
                    StartResult.CANCELLED
                }
            }
        }
    }

    fun tryCancel(cause: CancellationException, failure: Throwable? = null): CancelResult {
        return lock.withLock {
            when (state) {
                State.NEW -> {
                    cancelCause = cause
                    state = State.CANCELLING
                    CancelResult.FinishNow(children.toList())
                }

                State.ACTIVE -> {
                    cancelCause = cause
                    state = State.CANCELLING
                    val cancelResult = CancelResult.Requested(children.toList(), handler)
                    handler = null
                    cancelResult
                }

                State.COMPLETING -> {
                    cancelCause = cause
                    outcome = Result.failure(cause)
                    state = State.CANCELLING
                    CancelResult.ChildrenOnly(children.toList())
                }

                State.CANCELLING -> {
                    if (failure != null) addSuppressedToCause(failure)
                    handler = null
                    CancelResult.Ignored
                }

                else -> {
                    CancelResult.Ignored
                }
            }
        }
    }

    fun tryRegister(waiter: Continuation<Int?>): Result<Int?>? {
        return lock.withLock {
            if (state == State.COMPLETED || state == State.CANCELLED) {
                outcome
            } else {
                waitingQueue.add(waiter)
                null
            }
        }
    }

    fun registerCancelHandler(newHandler: (CancellationException) -> Unit): RegisterHandlerResult {
        return lock.withLock {
            when (state) {
                State.ACTIVE -> {
                    if (handler != null) throw IllegalStateException("handler is already registered")
                    handler = newHandler
                    RegisterHandlerResult.Registered
                }

                State.NEW, State.COMPLETING, State.COMPLETED -> {
                    RegisterHandlerResult.Ignored
                }

                State.CANCELLING, State.CANCELLED -> {
                    RegisterHandlerResult.AlreadyCancelled(cause = getCancelCause()!!)
                }
            }
        }
    }

    fun clearCancelHandler() {
        lock.withLock { handler = null }
    }

    fun complete(result: Result<Int?>): CompleteStep {
        return lock.withLock {
            when (state) {
                State.ACTIVE -> {
                    outcome = result
                    if (result.isSuccess) {
                        if (children.isEmpty()) {
                            state = State.COMPLETED
                            val res = CompleteResult(outcome = outcome!!, waiters = waitingQueue.toList())
                            waitingQueue.clear()
                            handler = null
                            CompleteStep.Finalized(res)
                        } else {
                            state = State.COMPLETING
                            CompleteStep.WaitChildren
                        }
                    } else {
                        if (children.isEmpty()) {
                            state = State.CANCELLED
                            val res = CompleteResult(outcome = outcome!!, waiters = waitingQueue.toList())
                            waitingQueue.clear()
                            handler = null
                            CompleteStep.Finalized(res)
                        } else {
                            state = State.CANCELLING
                            val e = result.exceptionOrNull()!!
                            cancelCause = (e as? CancellationException) ?: CancellationException(e)
                            CompleteStep.CancelChildren(children = children.toList())
                        }
                    }
                }

                State.CANCELLING -> {
                    if (outcome != null) throw IllegalStateException("already done")

                    val cause = cancelCause!!
                    if (result.isFailure) addSuppressedToCause(result.exceptionOrNull()!!)

                    outcome = Result.failure(cause)

                    if (children.isNotEmpty()) {
                        CompleteStep.WaitChildren
                    } else {
                        state = State.CANCELLED
                        val res = CompleteResult(outcome = outcome!!, waiters = waitingQueue.toList())
                        waitingQueue.clear()
                        handler = null
                        CompleteStep.Finalized(result = res)
                    }
                }

                State.NEW -> throw IllegalStateException("not started")

                else -> throw IllegalStateException("already done")
            }
        }
    }

    fun attach(child: ChildJob): AttachResult {
        return lock.withLock {
            when (state) {
                State.NEW, State.ACTIVE, State.COMPLETING -> {
                    if (!children.add(child)) throw IllegalStateException("this job is already attached")
                    AttachResult.ATTACHED
                }

                State.CANCELLING, State.CANCELLED -> {
                    AttachResult.PARENT_CANCELLED
                }

                State.COMPLETED -> {
                    AttachResult.PARENT_COMPLETED
                }
            }
        }
    }

    fun detach(child: ChildJob): CompleteResult? {
        return lock.withLock {
            if (!children.remove(child)) throw IllegalStateException("child not found")
            when (state) {
                State.CANCELLING -> {
                    if (outcome != null && children.isEmpty()) {
                        val waiters = ArrayDeque(waitingQueue)
                        waitingQueue.clear()
                        state = State.CANCELLED
                        handler = null
                        CompleteResult(outcome!!, waiters)
                    } else {
                        null
                    }
                }

                State.COMPLETING -> {
                    if (children.isEmpty()) {
                        state = if (outcome!!.isSuccess) {
                            State.COMPLETED
                        } else {
                            State.CANCELLED
                        }
                        val waiters = ArrayDeque(waitingQueue)
                        waitingQueue.clear()
                        handler = null
                        CompleteResult(outcome!!, waiters)
                    } else {
                        null
                    }
                }

                else -> {
                    null
                }
            }
        }
    }

    fun getCancelCause(): CancellationException? = lock.withLock { cancelCause }

    fun isCancelRequested(): Boolean = lock.withLock { cancelCause != null }

    private fun addSuppressedToCause(failure: Throwable) {
        lock.withLock {
            if (failure is CancellationException) return

            check(state == State.CANCELLING) { throw IllegalStateException("This function must be in CANCELLING STATE") }

            val exception = cancelCause?.cause ?: cancelCause

            if (failure in exception!!.suppressed) return

            exception.addSuppressed(failure)
        }
    }

    fun isActive(): Boolean = lock.withLock {
        when (state) {
            State.ACTIVE, State.COMPLETING -> true
            State.NEW, State.CANCELLED, State.CANCELLING, State.COMPLETED -> false
        }
    }

    // for test
    fun countChildrenProbe(): Int = children.size

    sealed class CompleteStep {
        data class Finalized(val result: CompleteResult) : CompleteStep()
        data object WaitChildren : CompleteStep()
        data class CancelChildren(val children: List<ChildJob>) : CompleteStep()
    }

    data class CompleteResult(
        val outcome: Result<Int?>,
        val waiters: List<Continuation<Int?>>
    )

    enum class State {
        NEW, ACTIVE, CANCELLING, CANCELLED, COMPLETED, COMPLETING
    }

    sealed class CancelResult {
        data class FinishNow(val children: List<ChildJob>) : CancelResult()
        data class Requested(
            val children: List<ChildJob>,
            val handler: ((CancellationException) -> Unit)?
        ) : CancelResult()
        data class ChildrenOnly(val children: List<ChildJob>) : CancelResult()
        data object Ignored : CancelResult()
    }

    enum class StartResult {
        STARTED, ALREADY_STARTED, CANCELLED
    }

    enum class AttachResult {
        ATTACHED, PARENT_CANCELLED, PARENT_COMPLETED
    }

    sealed class RegisterHandlerResult {
        data object Registered : RegisterHandlerResult()
        data class AlreadyCancelled(val cause: CancellationException) : RegisterHandlerResult()
        data object Ignored : RegisterHandlerResult()
    }
}