package thread_coroutine.dispatcher

import thread_coroutine.exception.MyDispatcherClosedException

interface MyDispatcherRejectionListener {
    fun onDispatchRejected(cause: MyDispatcherClosedException)
}