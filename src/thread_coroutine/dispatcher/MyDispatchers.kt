package thread_coroutine.dispatcher

object MyDispatchers {
    val DefaultDispatcher by lazy {
        MyDispatcher()
    }
}