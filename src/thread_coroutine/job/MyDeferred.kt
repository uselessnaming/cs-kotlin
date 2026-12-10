package thread_coroutine.job

import thread_coroutine.ChildJob
import kotlin.coroutines.Continuation

interface MyDeferred: ChildJob {
    fun await(waiter: Continuation<Int?>)
    fun awaitBlocking(): Int?
}