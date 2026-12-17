package thread_coroutine.test_coroutine_senario.experiment

import thread_coroutine.MyCoroutine
import thread_coroutine.MyTimer
import thread_coroutine.dispatcher.MyDispatcher
import java.lang.management.ManagementFactory
import java.util.concurrent.CountDownLatch
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext

// 4단계: MyThread vs MyCoroutine. 3단계(Thread vs kotlinx)와 같은 항목을 같은 방식으로 잰다.
// 차이점
//  - MyThread 에는 interrupt 와 sleep 이 없다. 취소는 "플래그 + 짧게 쪼갠 sleep"(스레드 안에서 Thread.sleep 을 쓴다)으로 구현한다.
//  - MyCoroutine 은 워커 스레드 1개짜리 MyDispatcher 에서 돌고, 타이머는 전역 MyTimer 스레드 1개를 쓴다.
//  - MyThread 는 상태가 바뀔 때마다 println 을 하지만, 측정 중에는 표준 출력을 버리므로 출력 비용(문자열 만들기 + 락)만 남는다.
// 스레드 쪽 최대 개수는 3단계와 같은 -Dexp.threadMax(기본 10000), 대기 시간은 -Dexp.sleepMs(기본 10000)를 따른다.

private fun mySleepMs() = System.getProperty("exp.sleepMs")?.toLongOrNull() ?: 10_000L

private fun myThreadMax() = System.getProperty("exp.threadMax")?.toIntOrNull() ?: 10_000

private fun myCommittedMb(): Long = try {
    val os = ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean
    os.committedVirtualMemorySize / 1024 / 1024
} catch (e: Throwable) {
    -1L
}

private fun myDiffMb(now: Long, base: Long): String = if (now < 0 || base < 0) "n/a" else (now - base).toString()

private fun myPercentile(sortedAscending: List<Double>, p: Double): Double =
    sortedAscending[minOf(sortedAscending.size - 1, (sortedAscending.size * p).toInt())]

// ---------- 4-1. 대기 중 자원 ----------

fun experimentMyWaiting() {
    val sleep = mySleepMs()
    report("[4-1] 대기 중 자원: 작업 N개가 각각 ${sleep}ms 대기(MyThread 안의 Thread.sleep / MyCoroutine + MyTimer). 대기 중 늘어난 스레드, 힙(MB), 커밋 메모리(MB)")
    report("      MyThread 는 N 이 ${myThreadMax()}를 넘으면 건너뛴다. MyCoroutine 의 타이머 스레드는 전역 싱글턴이라 처음 한 번만 '늘어난 스레드'에 잡힌다.")
    report("      '커밋'은 OS 가 확보한 가상 메모리(스레드 스택 예약분 포함)라 두 대상의 상대 비교로만 본다.")
    for (n in listOf(1_000, 10_000, 100_000).map { scaled(it) }) {
        if (n <= myThreadMax()) waitingMyThreads(n, sleep) else report("  MyThread    N=%-7d 건너뜀(threadMax 초과)".format(n))
        waitingMyCoroutines(n, sleep)
    }
}

private fun waitingMyThreads(n: Int, sleep: Long) {
    val ready = CountDownLatch(n)
    System.gc()
    val heapBase = usedHeapMb()
    val commBase = myCommittedMb()
    val base = liveThreads()
    resetPeakThreads()
    val t0 = System.nanoTime()
    try {
        val handles = List(n) {
            MyThreadRunner.create(Runnable {
                ready.countDown()
                Thread.sleep(sleep)
            })
        }
        handles.forEach { it.start() }
        ready.await()
        val startedMs = toMs(System.nanoTime() - t0)
        val extra = liveThreads() - base
        val heap = usedHeapMb() - heapBase
        val comm = myDiffMb(myCommittedMb(), commBase)
        handles.forEach { it.join() }
        val total = toMs(System.nanoTime() - t0)
        val warn = if (startedMs > sleep) "  [경고: 시작이 대기보다 오래 걸려 일부가 이미 끝남]" else ""
        report("  MyThread    N=%-7d 늘어난 스레드=%-6d 힙=%5d MB  커밋=%6s MB  시작 완료까지=%8s ms  전체=%8s ms%s".format(n, extra, heap, comm, fmt(startedMs), fmt(total), warn))
    } catch (e: Throwable) {
        report("  MyThread    N=$n  실패: ${e.javaClass.simpleName}: ${e.message}")
        Thread.sleep(sleep + 500)
    }
}

private fun waitingMyCoroutines(n: Int, sleep: Long) {
    val runner = MyCoroutineRunner()
    try {
        val plan = Plan(Kind.SLEEP, sleepMs = sleep)
        val tracker = Tracker(n)
        System.gc()
        val heapBase = usedHeapMb()
        val commBase = myCommittedMb()
        val base = liveThreads()
        resetPeakThreads()
        val t0 = System.nanoTime()
        val tasks = List(n) { runner.create(plan, tracker) }
        tasks.forEach { it.start() }
        val startedMs = toMs(System.nanoTime() - t0)
        Thread.sleep(minOf(500L, sleep / 4))
        val extra = liveThreads() - base
        val heap = usedHeapMb() - heapBase
        val comm = myDiffMb(myCommittedMb(), commBase)
        val finished = tracker.latch.await(sleep + 60_000, TimeUnit.MILLISECONDS)
        val total = toMs(System.nanoTime() - t0)
        val warn = if (!finished || tracker.completed.get() != n) "  [경고: 완료 ${tracker.completed.get()}/$n]" else ""
        report("  MyCoroutine N=%-7d 늘어난 스레드=%-6d 힙=%5d MB  커밋=%6s MB  시작 완료까지=%8s ms  전체=%8s ms%s".format(n, extra, heap, comm, fmt(startedMs), fmt(total), warn))
    } finally {
        runner.close()
    }
}

// ---------- 4-2. 생성/시작/종료 비용 ----------

fun experimentMyCreate() {
    report("[4-2] 생성 비용: 빈 작업 N개를 만들고(create) → 시작하고(start) → 모두 끝날 때까지(join). 5회 중앙값(ms)")
    report("      MyCoroutine 은 중단점 2번을 포함한다. 순서를 번갈아 바꾸고 실행 직전에 GC 를 한다.")
    for (n in listOf(1_000, 10_000, 100_000).map { scaled(it) }) {
        val th = mutableListOf<Triple<Double, Double, Double>>()
        val co = mutableListOf<Triple<Double, Double, Double>>()
        repeat(5) { round ->
            val doThread = { if (n <= myThreadMax()) { System.gc(); th += runMyThreadCreate(n) } }
            val doCo = { System.gc(); co += runMyCoroutineCreate(n) }
            if (round % 2 == 0) { doThread(); doCo() } else { doCo(); doThread() }
        }
        if (th.isNotEmpty()) report(myCreateLine("MyThread   ", n, th))
        else report("  MyThread    N=%-7d 건너뜀(threadMax 초과)".format(n))
        report(myCreateLine("MyCoroutine", n, co))
    }
}

private fun myCreateLine(name: String, n: Int, rs: List<Triple<Double, Double, Double>>): String {
    val c = median(rs.map { it.first })
    val s = median(rs.map { it.second })
    val j = median(rs.map { it.third })
    val total = c + s + j
    return "  $name N=%-7d create=%8s  start=%8s  join=%8s  합계=%8s  (개당 %s µs)".format(n, fmt(c), fmt(s), fmt(j), fmt(total), fmt(total * 1000 / n))
}

private fun runMyThreadCreate(n: Int): Triple<Double, Double, Double> {
    val t0 = System.nanoTime()
    val handles = List(n) { MyThreadRunner.create(Runnable { }) }
    val t1 = System.nanoTime()
    handles.forEach { it.start() }
    val t2 = System.nanoTime()
    handles.forEach { it.join() }
    val t3 = System.nanoTime()
    return Triple(toMs(t1 - t0), toMs(t2 - t1), toMs(t3 - t2))
}

private fun runMyCoroutineCreate(n: Int): Triple<Double, Double, Double> {
    val runner = MyCoroutineRunner()
    try {
        val tracker = Tracker(n)
        val plan = Plan(Kind.EMPTY)
        val t0 = System.nanoTime()
        val tasks = List(n) { runner.create(plan, tracker) }
        val t1 = System.nanoTime()
        tasks.forEach { it.start() }
        val t2 = System.nanoTime()
        tracker.latch.await(60, TimeUnit.SECONDS)
        val t3 = System.nanoTime()
        return Triple(toMs(t1 - t0), toMs(t2 - t1), toMs(t3 - t2))
    } finally {
        runner.close()
    }
}

// ---------- 4-3. 취소 반응 속도: 대기 중 ----------

fun experimentMyCancelSleeping() {
    report("[4-3] 취소 반응 속도(대기 중): 취소 요청 시점 → 작업이 실제로 끝난 시점. 20회 중앙값 / 최댓값(ms)")
    report("      MyThread 에는 interrupt 가 없어서 플래그를 확인하며 sleep 을 쪼갠다. 쪼개는 길이가 곧 최악의 반응 시간이다.")
    val trials = 20
    for (slice in listOf(10L, 100L)) {
        val thread = List(trials) { myThreadSleepCancel(slice) }
        report("  MyThread    플래그 + sleep ${slice}ms 조각     중앙값=%7s  최대=%7s".format(fmt(median(thread)), fmt(thread.max())))
    }
    val co = List(trials) { myCoroutineSleepCancel() }.filterNotNull()
    if (co.isEmpty()) report("  MyCoroutine cancel()                  한 번도 취소로 끝나지 않음")
    else report("  MyCoroutine cancel()                  중앙값=%7s  최대=%7s".format(fmt(median(co)), fmt(co.max())))
}

private fun myThreadSleepCancel(sliceMs: Long): Double {
    val flag = CancelFlag()
    val ready = CountDownLatch(1)
    val endedAt = AtomicLong(0)
    val handle = MyThreadRunner.create(Runnable {
        ready.countDown()
        val until = System.nanoTime() + 20_000_000_000L
        while (!flag.cancelled && System.nanoTime() < until) Thread.sleep(sliceMs)
        endedAt.set(System.nanoTime())
    })
    handle.start()
    ready.await()
    Thread.sleep(50)
    val t0 = System.nanoTime()
    flag.cancelled = true
    handle.join()
    return toMs(endedAt.get() - t0)
}

private fun myCoroutineSleepCancel(): Double? {
    val runner = MyCoroutineRunner()
    try {
        val tracker = Tracker(1)
        val task = runner.create(Plan(Kind.SLEEP, sleepMs = 20_000), tracker)
        task.start()
        Thread.sleep(50)
        val t0 = System.nanoTime()
        task.cancel()
        return if (tracker.latch.await(2, TimeUnit.SECONDS) && tracker.failed.get() == 1) toMs(tracker.lastDoneAt - t0) else null
    } finally {
        runner.close()
    }
}

// ---------- 4-4. 취소 반응 속도: 바쁜 루프 ----------

fun experimentMyCancelBusy() {
    report("[4-4] 취소 반응(바쁜 루프): 500ms 안에 멈췄는지 / 멈췄다면 몇 ms 걸렸는지. 확인하는 쪽 20회, 확인 안 하는 쪽 3회.")
    report("      MyThread 는 취소 수단이 플래그뿐이라 '확인 안 하는' 경우는 취소를 시도할 방법 자체가 없어 생략한다.")
    myBusyReport("MyThread    플래그 확인                  ", 20) { myThreadBusy() }
    myBusyReport("MyCoroutine cancel() / 루프가 확인 안 함 ", 3) { myCoroutineBusy(Kind.BUSY_NOCHECK) }
    myBusyReport("MyCoroutine cancel() / causeProbe 확인   ", 20) { myCoroutineBusy(Kind.BUSY_CHECK) }
    report("      (MyCoroutine 의 확인은 시험용 causeProbe() 로 잡의 락을 잡고 읽는다. ISSUES.md B19 참고)")
}

private fun myBusyReport(label: String, trials: Int, trial: () -> Double?) {
    val stopped = List(trials) { trial() }.filterNotNull()
    val text = if (stopped.isEmpty()) "${trials}회 모두 500ms 안에 멈추지 않음"
    else "멈춤 ${stopped.size}/${trials}회  중앙값=${fmt(median(stopped))}  최대=${fmt(stopped.max())}"
    report("  $label → $text")
}

private fun myThreadBusy(): Double? {
    val flag = CancelFlag()
    val ready = CountDownLatch(1)
    val endedAt = AtomicLong(0)
    val handle = MyThreadRunner.create(Runnable {
        ready.countDown()
        var x = 0L
        while (!flag.cancelled) x++
        sink = x
        endedAt.set(System.nanoTime())
    })
    handle.start()
    ready.await()
    Thread.sleep(50)
    val t0 = System.nanoTime()
    flag.cancelled = true
    handle.join()
    val ended = endedAt.get()
    return if (ended != 0L && toMs(ended - t0) < 500.0) toMs(ended - t0) else null
}

private fun myCoroutineBusy(kind: Kind): Double? {
    val runner = MyCoroutineRunner()
    try {
        val plan = Plan(kind)
        val tracker = Tracker(1)
        val task = runner.create(plan, tracker)
        task.start()
        Thread.sleep(50)
        val t0 = System.nanoTime()
        task.cancel()
        val stopped = tracker.latch.await(500, TimeUnit.MILLISECONDS)
        val result = if (stopped) toMs(tracker.lastDoneAt - t0) else null
        plan.safety.set(true)
        tracker.latch.await(5, TimeUnit.SECONDS)
        return result
    } finally {
        runner.close()
    }
}

// ---------- 4-5. 타이머 정확도 ----------

fun experimentMyTimerAccuracy() {
    val n = scaled(2_000)
    val sleep = 200L
    report("[4-5] 타이머 정확도: 작업 ${n}개가 동시에 ${sleep}ms 대기했을 때 '실제 대기 시간 - ${sleep}ms'(늦게 깨어난 정도, ms). 중앙값 / 99% / 최대")
    repeat(2) { myTimerThreads(scaled(200), sleep); myTimerCoroutines(scaled(200), sleep) } // 워밍업
    val th = myTimerThreads(n, sleep)
    report("  MyThread    N=%-6d 중앙값=%7s  99%%=%7s  최대=%7s".format(n, fmt(median(th)), fmt(myPercentile(th.sorted(), 0.99)), fmt(th.max())))
    val co = myTimerCoroutines(n, sleep)
    report("  MyCoroutine N=%-6d 중앙값=%7s  99%%=%7s  최대=%7s".format(n, fmt(median(co)), fmt(myPercentile(co.sorted(), 0.99)), fmt(co.max())))
}

private fun myTimerThreads(n: Int, sleep: Long): List<Double> {
    val late = DoubleArray(n)
    val done = CountDownLatch(n)
    val handles = List(n) { i ->
        MyThreadRunner.create(Runnable {
            val t0 = System.nanoTime()
            Thread.sleep(sleep)
            late[i] = toMs(System.nanoTime() - t0) - sleep
            done.countDown()
        })
    }
    handles.forEach { it.start() }
    done.await()
    handles.forEach { it.join() }
    return late.toList()
}

// 코루틴은 중단점 2번(각 sleep/2)이라, 첫 중단점에 들어가는 순간부터 끝날 때까지를 대기 시간으로 본다.
private fun myTimerCoroutines(n: Int, sleep: Long): List<Double> {
    val dispatcher = MyDispatcher()
    try {
        val late = DoubleArray(n)
        val startedAt = LongArray(n)
        val done = CountDownLatch(n)
        val coroutines = List(n) { i ->
            val completion = object : Continuation<Int?> {
                override val context = EmptyCoroutineContext
                override fun resumeWith(result: Result<Int?>) {
                    late[i] = toMs(System.nanoTime() - startedAt[i]) - sleep
                    done.countDown()
                }
            }
            MyCoroutine(dispatcher, completion) { c ->
                if (startedAt[i] == 0L) startedAt[i] = System.nanoTime()
                MyTimer.schedule(sleep / 2, c, 1)
            }
        }
        coroutines.forEach { it.start() }
        done.await()
        return late.toList()
    } finally {
        dispatcher.close()
    }
}

// ---------- 4-6. 전환(핸드오프) 비용 ----------

fun experimentMySwitch() {
    val m = scaled(50_000)
    report("[4-6] 전환 비용: 비교 대상이 서로 달라서 '같은 시험'이 아니라 참고용이다.")
    report("      MyThread: 두 스레드가 공을 주고받기(왕복 ${m}회 = 전달 ${m * 2}회). 전달 1회당 µs")
    report("      MyCoroutine: 빈 코루틴 ${m}개, 각각 중단→재개 2번. 중단→재개 1회당 µs (생성/시작/종료 비용이 섞여 있음)")
    repeat(2) { myPingPongThreads(scaled(2_000)); myResumeCoroutines(scaled(2_000)) } // 워밍업
    val th = List(3) { myPingPongThreads(m) }
    val co = List(3) { myResumeCoroutines(m) }
    report("  MyThread    (SynchronousQueue)        전달 1회당 %s µs".format(fmt(median(th) * 1000 / (m * 2))))
    report("  MyCoroutine (Kind.EMPTY, 중단→재개)    1회당 %s µs".format(fmt(median(co) * 1000 / (m * 2))))
}

private fun myPingPongThreads(m: Int): Double {
    val ping = SynchronousQueue<Int>()
    val pong = SynchronousQueue<Int>()
    val a = MyThreadRunner.create(Runnable { repeat(m) { ping.put(it); pong.take() } })
    val b = MyThreadRunner.create(Runnable { repeat(m) { ping.take(); pong.put(it) } })
    val t0 = System.nanoTime()
    a.start(); b.start()
    a.join(); b.join()
    return toMs(System.nanoTime() - t0)
}

private fun myResumeCoroutines(n: Int): Double {
    val runner = MyCoroutineRunner()
    try {
        val tracker = Tracker(n)
        val plan = Plan(Kind.EMPTY)
        val tasks = List(n) { runner.create(plan, tracker) }
        System.gc()
        val t0 = System.nanoTime()
        tasks.forEach { it.start() }
        tracker.latch.await(60, TimeUnit.SECONDS)
        return toMs(System.nanoTime() - t0)
    } finally {
        runner.close()
    }
}
