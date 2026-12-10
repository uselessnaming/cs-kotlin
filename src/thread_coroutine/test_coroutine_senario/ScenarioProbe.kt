package thread_coroutine.test_coroutine_senario

import thread_coroutine.*
import thread_coroutine.MyJob.AttachResult
import thread_coroutine.dispatcher.MyDispatchers

import java.util.concurrent.locks.ReentrantLock

// 테스트 전용: MyJob 내부 상태를 리플렉션으로 읽는다 (본문 클래스에 테스트용 코드를 넣지 않기 위함).
private fun jobOf(support: MyJobSupport): MyJob {
    val f = MyJobSupport::class.java.getDeclaredField("job")
    f.isAccessible = true
    return f.get(support) as MyJob
}

private inline fun <T> readLocked(job: MyJob, read: () -> T): T {
    val lockField = MyJob::class.java.getDeclaredField("lock").apply { isAccessible = true }
    val lock = lockField.get(job) as ReentrantLock
    lock.lock()
    try { return read() } finally { lock.unlock() }
}

fun stateOf(support: MyJobSupport): MyJob.State {
    val job = jobOf(support)
    val f = MyJob::class.java.getDeclaredField("state").apply { isAccessible = true }
    return readLocked(job) { f.get(job) as MyJob.State }
}

fun childCountOf(support: MyJobSupport): Int {
    val job = jobOf(support)
    val f = MyJob::class.java.getDeclaredField("children").apply { isAccessible = true }
    return readLocked(job) { (f.get(job) as Collection<*>).size }
}
