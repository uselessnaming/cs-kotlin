package thread_coroutine.dispatcher

import thread_coroutine.MyDispatcher

object MyDispatchers {
    val DefaultDispatcher by lazy {
        MyDispatcher()
    }
}