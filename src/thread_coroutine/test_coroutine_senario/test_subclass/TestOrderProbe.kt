package thread_coroutine.test_coroutine_senario.test_subclass

import thread_coroutine.MyJobSupport
import kotlin.coroutines.cancellation.CancellationException

// 테스트 전용: protected 멤버(job, onCancelRequested 등)에 접근하려고 MyJobSupport를 상속한다.
class TestOrderProbe : MyJobSupport() {
    override fun onCancelRequested(cause: CancellationException) { Thread { finish(Result.failure(cause)) }.start() } // 다른 스레드가 코루틴을 재개해 종료시키는 상황
    override fun onFinalized(outcome: Result<Int?>) {}
    fun begin() = job.tryStart()
    fun register(h: (CancellationException) -> Unit) = job.registerCancelHandler(h)
}
