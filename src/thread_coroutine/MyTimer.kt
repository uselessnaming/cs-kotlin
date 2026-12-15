package thread_coroutine

import thread_coroutine.continuation.MyCancellableContinuation
import java.util.concurrent.DelayQueue

object MyTimer {
    private val queue = DelayQueue<TimeEntry>()

    private val worker: Thread = Thread {
        while (true) {
            try {
                val entry = queue.take()
                entry.cont.resumeWith(Result.success(entry.value))
            } catch (e: Exception) {
                println(e.localizedMessage)
            }
        }
    }

    init {
        worker.isDaemon = true
        worker.start()
    }

    fun schedule(delayMillis: Long, cont: MyCancellableContinuation, value: Int) {
        val timeEntry = TimeEntry(delayMillis, cont, value)
        queue.add(timeEntry)
        cont.invokeOnCancellation { queue.remove(timeEntry) }
    }
}