package thread_coroutine.dispatcher

import thread_coroutine.dispatcher.MyDispatcher

object MyDispatchers {
    val DefaultDispatcher by lazy {
        MyDispatcher()
    }
}