package thread_coroutine.test_coroutine_senario

import thread_coroutine.*
import thread_coroutine.test_coroutine_senario.test_subclass.TestBothThrow
import thread_coroutine.test_coroutine_senario.test_subclass.TestHookProbe
import thread_coroutine.test_coroutine_senario.test_subclass.TestOrderProbe
import thread_coroutine.job.MyDeferred
import thread_coroutine.dispatcher.MyDispatchers
import thread_coroutine.continuation.MyCancellableContinuation
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException

// H5: 핸들러가 예외를 던져도 onCancelRequested(코루틴에 취소를 알리는 훅)는 실행되어야 한다
fun mainCancelHandlerHook() {
    val p = TestHookProbe(); p.begin()
    p.register { throw RuntimeException("handlerBoom") }
    val ex = runCatching { p.cancel() }.exceptionOrNull()
    println("H5 핸들러가 예외를 던짐: cancel() 예외=" + (ex?.javaClass?.simpleName + ": " + ex?.message) + "  onCancelRequested 호출 수=" + p.hookCalls.get() + "  (기대 1)")

    val q = TestHookProbe(); q.begin()
    val ex2 = runCatching { q.cancel() }.exceptionOrNull()
    println("H6 핸들러 없음: cancel() 예외=" + (ex2?.javaClass?.simpleName ?: "없음") + "  onCancelRequested 호출 수=" + q.hookCalls.get() + "  (기대 1)")
}

// H7: 핸들러와 onCancelRequested가 둘 다 예외를 던질 때 (첫 번째가 주 예외, 두 번째는 suppressed)
fun mainCancelHandlerBoth() {
    val b = TestBothThrow(); b.begin()
    b.register { throw RuntimeException("handlerBoom") }
    val ex = runCatching { b.cancel() }.exceptionOrNull()
    println("H7 둘 다 예외: 던져진 예외=" + ex?.javaClass?.simpleName + ": " + ex?.message + "  suppressed=" + ex?.suppressed?.map { it.javaClass.simpleName + ": " + it.message })
}

// H8: 잡이 종료로 보이는 시점(joinBlocking 반환)에 정리 핸들러가 이미 끝나 있는가
fun mainCancelHandlerOrder() {
    var early = 0
    repeat(5000) {
        val p = TestOrderProbe(); p.begin()
        val done = java.util.concurrent.atomic.AtomicBoolean(false)
        p.register { spin(20_000); done.set(true) }
        val joiner = th { p.joinBlocking(); if (!done.get()) early++ }
        Thread.sleep(0, 200_000)
        p.cancel()
        joiner.join(3000)
    }
    println("H8 종료가 보인 시점에 정리 핸들러가 아직 안 끝났던 횟수 = $early / 5000")
}
