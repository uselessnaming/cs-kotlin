package thread_coroutine

import kotlin.coroutines.Continuation

interface ChildJob {
    fun setParent(parent: ParentJob?)
    fun cancel()
    fun join(waiter: Continuation<Int?>)
}