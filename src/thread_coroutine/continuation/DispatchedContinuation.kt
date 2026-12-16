package thread_coroutine.continuation

import thread_coroutine.dispatcher.MyDispatcher
import thread_coroutine.dispatcher.MyDispatcherRejectionListener
import thread_coroutine.dispatcher.MyDispatchers
import thread_coroutine.exception.MyDispatcherClosedException
import thread_coroutine.utils.runAll
import kotlin.coroutines.Continuation
import kotlin.coroutines.CoroutineContext

class DispatchedContinuation(
    private val delegate: Continuation<Int?>,
    private val dispatcher: MyDispatcher,
    private val listener: MyDispatcherRejectionListener,
    private val fallback: MyDispatcher = MyDispatchers.DefaultDispatcher
) : Continuation<Int?> {
    override val context: CoroutineContext = delegate.context

    override fun resumeWith(result: Result<Int?>) {
        try {
            dispatcher.dispatch { delegate.resumeWith(result) }
        } catch (e: MyDispatcherClosedException) {
            runAll (
                { listener.onDispatchRejected(e) },
                { fallback.dispatch{ delegate.resumeWith(result) } }
            )
        }
    }
}