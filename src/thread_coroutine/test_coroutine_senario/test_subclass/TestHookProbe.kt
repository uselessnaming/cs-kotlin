package thread_coroutine.test_coroutine_senario.test_subclass

import thread_coroutine.MyJobSupport
import kotlin.coroutines.cancellation.CancellationException
import java.util.concurrent.atomic.AtomicInteger

// 테스트 전용: protected 멤버(job, onCancelRequested 등)에 접근하려고 MyJobSupport를 상속한다.
class TestHookProbe : MyJobSupport() {
    val hookCalls = AtomicInteger()
    override fun onCancelRequested(cause: CancellationException) { hookCalls.incrementAndGet() }
    override fun onFinalized(outcome: Result<Int?>) {}
    fun begin() = job.tryStart()
    fun register(h: (CancellationException) -> Unit) = job.registerCancelHandler(h)
}
