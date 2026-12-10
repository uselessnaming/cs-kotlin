package thread_coroutine.test_coroutine_senario

import thread_coroutine.*
import thread_coroutine.MyJob.AttachResult
import thread_coroutine.dispatcher.MyDispatchers
import java.util.concurrent.atomic.AtomicInteger
fun mainSP() {
    var bothOk = 0; var oneOk = 0; var noneOk = 0
    repeat(50000) {
        val child = MyCoroutine(disp, CountingCompletion(), fast())
        val g1 = MyScope(); val g2 = MyScope()
        val ok = AtomicInteger()
        val a = th { try { child.setParent(g1); ok.incrementAndGet() } catch (e: IllegalStateException) {} }
        val b = th { try { child.setParent(g2); ok.incrementAndGet() } catch (e: IllegalStateException) {} }
        a.join(); b.join()
        when (ok.get()) { 2 -> bothOk++; 1 -> oneOk++; else -> noneOk++ }
    }
    println("setParent 동시 호출 50000회: 둘 다 성공(규칙 위반)=$bothOk  한쪽만 성공(정상)=$oneOk  둘 다 실패=$noneOk")
}

fun mainSP2() {
    val done = MyScope(); done.run { 1 }
    val r = runCatching { done.launch(awaitValue = { }) }
    println("종료된 스코프에 launch(거절 경로) → " + r.fold({ "정상 반환" }, { "예외 ${it.javaClass.simpleName}: ${it.message}" }))
    val c = MyCoroutine(disp, CountingCompletion(), fast())
    println("부모 없는 자식 setParent(null) → " + runCatching { c.setParent(null) }.fold({ "정상" }, { "예외 ${it.message}" }))
    val g = MyScope()
    c.setParent(g)
    println("부모 있는 자식 setParent(null) → " + runCatching { c.setParent(null) }.fold({ "정상" }, { "예외 ${it.message}" }))
}
