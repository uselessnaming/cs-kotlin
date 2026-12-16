package thread_coroutine.test_coroutine_senario

import thread_coroutine.*
import java.util.concurrent.DelayQueue

private fun timerQueue(): DelayQueue<*> =
    MyTimer::class.java.getDeclaredField("queue").apply { isAccessible = true }.get(MyTimer) as DelayQueue<*>

fun mainTimerScenarios() {
    val q = timerQueue()
    val base = q.size
    // L1: 60초 delay 코루틴 20000개를 시작한 뒤 전부 취소
    val s = MyScope()
    s.run { sc ->
        val list = (1..20000).map { sc.launch(awaitValue = { c -> MyTimer.schedule(60_000, c, 1) }) }
        Thread.sleep(800)
        println("L1 시작 후 큐 크기 = ${q.size - base}")
        val t0 = System.nanoTime()
        list.forEach { it.cancel() }
        val ms = (System.nanoTime() - t0) / 1_000_000
        Thread.sleep(500)
        println("L1 전부 cancel() 후 큐 크기 = ${q.size - base} (기대 0), cancel 20000회에 걸린 시간 = ${ms}ms")
        1
    }
    // L2: start와 cancel을 다른 스레드에서 랜덤 타이밍으로 동시에 → 항목이 큐에 남지 않아야 한다
    var bad = 0; var dup = 0; var hang = 0
    repeat(5000) {
        val oc = CountingCompletion()
        val k = MyCoroutine(disp, oc, { c -> MyTimer.schedule(60_000, c, 1) })
        val a = th { k.start() }
        val b = th { spin(rnd(60_000)); k.cancel() }
        a.join(3000); b.join(3000)
        if (a.isAlive || b.isAlive) { hang++; return@repeat }
        waitChild(oc, 3000)
        if (oc.count.get() != 1) dup++
    }
    Thread.sleep(500)
    println("L2 start vs cancel 5000회: 완료콜백 1회가 아닌 경우=$dup  hang=$hang  남은 큐 항목=${q.size - base} (기대 0)")
    // L3: 정상 흐름(60초 대신 짧은 delay) → 타이머가 정상 재개하고 큐가 비는지
    val oc = CountingCompletion()
    val k = MyCoroutine(disp, oc, { c -> MyTimer.schedule(50, c, 100) })
    k.start(); waitChild(oc, 3000)
    println("L3 정상 delay 2번: 결과=${oc.res} 큐=${q.size - base}")
}
