package thread_coroutine

import kotlin.coroutines.Continuation

interface ChildJob {
    fun cancel()
    fun join(waiter: Continuation<Int?>)
}