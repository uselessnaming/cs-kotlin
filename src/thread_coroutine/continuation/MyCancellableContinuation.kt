package thread_coroutine.continuation

import kotlin.coroutines.Continuation
import kotlin.coroutines.cancellation.CancellationException

interface MyCancellableContinuation: Continuation<Int?> {
    fun invokeOnCancellation(handler: (CancellationException) -> Unit)
}