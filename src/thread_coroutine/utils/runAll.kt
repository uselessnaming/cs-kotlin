package thread_coroutine.utils

fun runAll(vararg steps: () -> Unit) {
    var exception: Throwable? = null

    for (step in steps) {
        try {
            step()
        } catch (e: Throwable) {
            if (exception == null) exception = e
            else exception.addSuppressed(e)
        }
    }

    if (exception != null) throw exception
}