package thread_coroutine

import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.coroutines.Continuation
import kotlin.coroutines.cancellation.CancellationException

class MyJob {
    private var state = State.NEW
    private var outcome: Result<Int?>? = null
    private val children: LinkedHashSet<ChildJob> = linkedSetOf()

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

                State.ACTIVE, State.COMPLETED -> {
                    StartResult.ALREADY_STARTED
                }

                else -> {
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
                    CancelResult.Requested(children.toList())
                }

                State.COMPLETING -> {
                    cancelCause = cause
                    outcome = Result.failure(cause)
                    state = State.CANCELLING
                    CancelResult.ChildrenOnly(children.toList())
                }

                State.CANCELLING -> {
                    val target = cancelCause!!.cause ?: cancelCause
                    if (failure != null) {
                        if (target!!.suppressed.all { it !== failure }) {
                            target.addSuppressed(failure)
                        }
                    }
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

    fun complete(result: Result<Int?>): CompleteResult? {
        return lock.withLock {
            val dq = ArrayDeque<Continuation<Int?>>()
            when (state) {
                State.ACTIVE -> {
                    outcome = result
                    if (children.isNotEmpty()) {
                        state = State.COMPLETING
                        return null
                    } else {
                        state = if (result.isSuccess) {
                            State.COMPLETED
                        } else {
                            State.CANCELLED
                        }
                    }
                }

                State.CANCELLING -> {
                    if (outcome != null) throw IllegalStateException("already done")

                    val cause = cancelCause!!
                    if (result.isFailure) {
                        cause.addSuppressed(result.exceptionOrNull()!!)
                    }

                    outcome = Result.failure(cause)

                    if (children.isNotEmpty()) return null
                    state = State.CANCELLED
                }

                State.NEW -> throw IllegalStateException("not started")
                else -> throw IllegalStateException("already done")
            }

            while (waitingQueue.isNotEmpty()) dq.add(waitingQueue.removeFirst())

            CompleteResult(outcome!!, dq)
        }
    }

    fun attach(child: ChildJob): AttachResult {
        return lock.withLock {
            when (state) {
                State.NEW, State.ACTIVE -> {
                    if (!children.add(child)) throw IllegalStateException("this job is already attached")
                    AttachResult.ATTACHED
                }

                State.CANCELLING, State.CANCELLED -> {
                    AttachResult.PARENT_CANCELLED
                }

                else -> throw IllegalStateException("this job is already done")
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

    // for test
    fun countChildrenProbe(): Int = children.size

    data class CompleteResult(
        val outcome: Result<Int?>,
        val waiters: List<Continuation<Int?>>
    )

    enum class State {
        NEW, ACTIVE, CANCELLING, CANCELLED, COMPLETED, COMPLETING
    }

    sealed class CancelResult {
        data class FinishNow(val children: List<ChildJob>) : CancelResult()
        data class Requested(val children: List<ChildJob>) : CancelResult()
        data class ChildrenOnly(val children: List<ChildJob>) : CancelResult()
        data object Ignored : CancelResult()
    }

    enum class StartResult {
        STARTED, ALREADY_STARTED, CANCELLED
    }

    enum class AttachResult {
        ATTACHED, PARENT_CANCELLED
    }
}