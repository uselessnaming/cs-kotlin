package thread_coroutine.test_coroutine_senario.experiment

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import java.lang.management.ManagementFactory
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

// 3단계: 라이브러리 Thread vs 라이브러리 코루틴(kotlinx.coroutines). 코루틴 쪽은 워커 스레드 1개짜리 디스패처에서 돌린다.
// 스레드를 많이 만드는 시험은 컴퓨터에 부담이 되므로 스레드 쪽 최대 개수를 -Dexp.threadMax=10000(기본)으로 제한한다.

private fun versusSleepMs() = System.getProperty("exp.sleepMs")?.toLongOrNull() ?: 10_000L

private fun threadMax() = System.getProperty("exp.threadMax")?.toIntOrNull() ?: 10_000

// 프로세스가 OS 에서 확보한 가상 메모리(스레드 스택 포함). OS 마다 의미가 조금 달라서 "증가량"으로만 본다. 지원하지 않으면 -1.
private fun committedMb(): Long = try {
    val os = ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean
    os.committedVirtualMemorySize / 1024 / 1024
} catch (e: Throwable) {
    -1L
}

private fun diffMb(now: Long, base: Long): String = if (now < 0 || base < 0) "n/a" else (now - base).toString()

private fun percentile(sortedAscending: List<Double>, p: Double): Double =
    sortedAscending[minOf(sortedAscending.size - 1, (sortedAscending.size * p).toInt())]

// ---------- 3-1. 대기 중 자원 ----------

fun experimentVersusWaiting() {
    val sleep = versusSleepMs()
    report("[3-1] 대기 중 자원: 작업 N개가 각각 ${sleep}ms 대기(Thread.sleep / delay). 대기 중 늘어난 스레드, 힙(MB), 프로세스 커밋 메모리(MB)")
    report("      스레드는 N 이 ${threadMax()}를 넘으면 건너뛴다(-Dexp.threadMax 로 변경).")
    report("      '커밋'은 OS 가 프로세스에 확보한 가상 메모리라 스레드 스택(예약분 포함)이 들어간다. 실제 물리 메모리 사용량과는 다르므로 두 대상의 상대 비교로만 본다.")
    for (n in listOf(1_000, 10_000, 100_000).map { scaled(it) }) {
        if (n <= threadMax()) waitingThreads(n, sleep) else report("  Thread     N=%-7d 건너뜀(threadMax 초과)".format(n))
        waitingCoroutines(n, sleep)
    }
}

private fun waitingThreads(n: Int, sleep: Long) {
    val ready = CountDownLatch(n)
    System.gc()
    val heapBase = usedHeapMb()
    val commBase = committedMb()
    val base = liveThreads()
    resetPeakThreads()
    val t0 = System.nanoTime()
    try {
        val handles = List(n) {
            LibraryThreadRunner.create(Runnable {
                ready.countDown()
                Thread.sleep(sleep)
            })
        }
        handles.forEach { it.start() }
        ready.await()
        val startedMs = toMs(System.nanoTime() - t0)
        val extra = liveThreads() - base
        val heap = usedHeapMb() - heapBase
        val comm = diffMb(committedMb(), commBase)
        handles.forEach { it.join() }
        val total = toMs(System.nanoTime() - t0)
        val warn = if (startedMs > sleep) "  [경고: 시작이 대기보다 오래 걸려 일부가 이미 끝남]" else ""
        report("  Thread     N=%-7d 늘어난 스레드=%-6d 힙=%5d MB  커밋=%6s MB  시작 완료까지=%8s ms  전체=%8s ms%s".format(n, extra, heap, comm, fmt(startedMs), fmt(total), warn))
    } catch (e: Throwable) {
        report("  Thread     N=$n  실패: ${e.javaClass.simpleName}: ${e.message}")
        Thread.sleep(sleep + 500)
    }
}

private fun waitingCoroutines(n: Int, sleep: Long) {
    val runner = LibraryCoroutineRunner()
    try {
        val plan = Plan(Kind.SLEEP, sleepMs = sleep)
        val tracker = Tracker(n)
        System.gc()
        val heapBase = usedHeapMb()
        val commBase = committedMb()
        val base = liveThreads()
        resetPeakThreads()
        val t0 = System.nanoTime()
        val tasks = List(n) { runner.create(plan, tracker) }
        tasks.forEach { it.start() }
        val startedMs = toMs(System.nanoTime() - t0)
        Thread.sleep(minOf(500L, sleep / 4)) // 모두 delay 에 들어가기를 잠시 기다린다
        val extra = liveThreads() - base
        val heap = usedHeapMb() - heapBase
        val comm = diffMb(committedMb(), commBase)
        val finished = tracker.latch.await(sleep + 60_000, TimeUnit.MILLISECONDS)
        val total = toMs(System.nanoTime() - t0)
        val warn = if (!finished || tracker.completed.get() != n) "  [경고: 완료 ${tracker.completed.get()}/$n]" else ""
        report("  kotlinx    N=%-7d 늘어난 스레드=%-6d 힙=%5d MB  커밋=%6s MB  시작 완료까지=%8s ms  전체=%8s ms%s".format(n, extra, heap, comm, fmt(startedMs), fmt(total), warn))
    } finally {
        runner.close()
    }
}

// ---------- 3-2. 생성/시작/종료 비용 ----------

fun experimentVersusCreate() {
    report("[3-2] 생성 비용: 빈 작업 N개를 만들고(create) → 시작하고(start) → 모두 끝날 때까지(join). 5회 중앙값(ms)")
    report("      코루틴은 중단점(yield) 2번을 포함한다. 순서를 번갈아 바꾸고 실행 직전에 GC 를 한다.")
    for (n in listOf(1_000, 10_000, 100_000).map { scaled(it) }) {
        val th = mutableListOf<Triple<Double, Double, Double>>()
        val co = mutableListOf<Triple<Double, Double, Double>>()
        repeat(5) { round ->
            val doThread = { if (n <= threadMax()) { System.gc(); th += runThreadCreate(n) } }
            val doCo = { System.gc(); co += runCoroutineCreate(n) }
            if (round % 2 == 0) { doThread(); doCo() } else { doCo(); doThread() }
        }
        if (th.isNotEmpty()) report(createLine("Thread     ", n, th))
        else report("  Thread     N=%-7d 건너뜀(threadMax 초과)".format(n))
        report(createLine("kotlinx    ", n, co))
    }
}

private fun createLine(name: String, n: Int, rs: List<Triple<Double, Double, Double>>): String {
    val c = median(rs.map { it.first })
    val s = median(rs.map { it.second })
    val j = median(rs.map { it.third })
    val total = c + s + j
    return "  $name N=%-7d create=%8s  start=%8s  join=%8s  합계=%8s  (개당 %s µs)".format(n, fmt(c), fmt(s), fmt(j), fmt(total), fmt(total * 1000 / n))
}

private fun runThreadCreate(n: Int): Triple<Double, Double, Double> {
    val t0 = System.nanoTime()
    val handles = List(n) { LibraryThreadRunner.create(Runnable { }) }
    val t1 = System.nanoTime()
    handles.forEach { it.start() }
    val t2 = System.nanoTime()
    handles.forEach { it.join() }
    val t3 = System.nanoTime()
    return Triple(toMs(t1 - t0), toMs(t2 - t1), toMs(t3 - t2))
}

private fun runCoroutineCreate(n: Int): Triple<Double, Double, Double> {
    val runner = LibraryCoroutineRunner()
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

// ---------- 3-3. 취소 반응 속도: 대기 중 ----------

fun experimentVersusCancelSleeping() {
    report("[3-3] 취소 반응 속도(대기 중): 취소 요청 시점 → 작업이 실제로 끝난 시점. 20회 중앙값 / 최댓값(ms)")
    val trials = 20
    val thread = List(trials) { threadSleepCancel() }
    report("  Thread  interrupt()           중앙값=%7s  최대=%7s".format(fmt(median(thread)), fmt(thread.max())))
    val co = List(trials) { coroutineSleepCancel() }.filterNotNull()
    if (co.isEmpty()) report("  kotlinx cancel()              한 번도 취소로 끝나지 않음")
    else report("  kotlinx cancel()              중앙값=%7s  최대=%7s".format(fmt(median(co)), fmt(co.max())))
}

private fun threadSleepCancel(): Double {
    val ready = CountDownLatch(1)
    val endedAt = AtomicLong(0)
    val handle = LibraryThreadRunner.create(Runnable {
        ready.countDown()
        try {
            Thread.sleep(20_000)
        } catch (_: InterruptedException) {
        }
        endedAt.set(System.nanoTime())
    })
    handle.start()
    ready.await()
    Thread.sleep(50)
    val t0 = System.nanoTime()
    handle.interrupt()
    handle.join()
    return toMs(endedAt.get() - t0)
}

private fun coroutineSleepCancel(): Double? {
    val runner = LibraryCoroutineRunner()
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

// ---------- 3-4. 취소 반응 속도: 바쁜 루프 ----------

fun experimentVersusCancelBusy() {
    report("[3-4] 취소 반응(바쁜 루프): 500ms 안에 멈췄는지 / 멈췄다면 몇 ms 걸렸는지. 확인하는 쪽 20회, 확인 안 하는 쪽 3회.")
    versusBusyReport("Thread  interrupt() / 루프가 확인 안 함      ", 3) { threadBusy(check = false) }
    versusBusyReport("Thread  interrupt() / isInterrupted 확인    ", 20) { threadBusy(check = true) }
    versusBusyReport("kotlinx cancel()    / 루프가 확인 안 함      ", 3) { coroutineBusy(Kind.BUSY_NOCHECK) }
    versusBusyReport("kotlinx cancel()    / isActive 확인         ", 20) { coroutineBusy(Kind.BUSY_CHECK) }
}

private fun versusBusyReport(label: String, trials: Int, trial: () -> Double?) {
    val stopped = List(trials) { trial() }.filterNotNull()
    val text = if (stopped.isEmpty()) "${trials}회 모두 500ms 안에 멈추지 않음"
    else "멈춤 ${stopped.size}/${trials}회  중앙값=${fmt(median(stopped))}  최대=${fmt(stopped.max())}"
    report("  $label → $text")
}

private fun threadBusy(check: Boolean): Double? {
    val safety = java.util.concurrent.atomic.AtomicBoolean(false)
    val ready = CountDownLatch(1)
    val endedAt = AtomicLong(0)
    val handle = LibraryThreadRunner.create(Runnable {
        ready.countDown()
        var x = 0L
        if (check) while (!Thread.currentThread().isInterrupted && !safety.get()) x++
        else while (!safety.get()) x++
        sink = x
        endedAt.set(System.nanoTime())
    })
    handle.start()
    ready.await()
    Thread.sleep(50)
    val t0 = System.nanoTime()
    handle.interrupt()
    var result: Double? = null
    while (System.nanoTime() - t0 < 500_000_000L) {
        val ended = endedAt.get()
        if (ended != 0L) {
            result = toMs(ended - t0)
            break
        }
        Thread.sleep(1)
    }
    safety.set(true)
    handle.join()
    return result
}

private fun coroutineBusy(kind: Kind): Double? {
    val runner = LibraryCoroutineRunner()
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

// ---------- 3-5. 타이머 정확도 ----------

fun experimentVersusTimerAccuracy() {
    val n = scaled(2_000)
    val sleep = 200L
    report("[3-5] 타이머 정확도: 작업 ${n}개가 동시에 ${sleep}ms 대기했을 때 '실제 대기 시간 - ${sleep}ms'(늦게 깨어난 정도, ms). 중앙값 / 99% / 최대")
    repeat(2) { timerThreads(scaled(200), sleep); timerCoroutines(scaled(200), sleep) } // 워밍업
    val th = timerThreads(n, sleep)
    report("  Thread  N=%-6d 중앙값=%7s  99%%=%7s  최대=%7s".format(n, fmt(median(th)), fmt(percentile(th.sorted(), 0.99)), fmt(th.max())))
    val co = timerCoroutines(n, sleep)
    report("  kotlinx N=%-6d 중앙값=%7s  99%%=%7s  최대=%7s".format(n, fmt(median(co)), fmt(percentile(co.sorted(), 0.99)), fmt(co.max())))
}

private fun timerThreads(n: Int, sleep: Long): List<Double> {
    val late = DoubleArray(n)
    val done = CountDownLatch(n)
    val handles = List(n) { i ->
        LibraryThreadRunner.create(Runnable {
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

private fun timerCoroutines(n: Int, sleep: Long): List<Double> {
    val executor = Executors.newSingleThreadExecutor { r -> Thread(r).apply { isDaemon = true } }
    val dispatcher = executor.asCoroutineDispatcher()
    try {
        val late = DoubleArray(n)
        val done = CountDownLatch(n)
        val scope = CoroutineScope(dispatcher)
        repeat(n) { i ->
            scope.launch {
                val t0 = System.nanoTime()
                delay(sleep)
                late[i] = toMs(System.nanoTime() - t0) - sleep
                done.countDown()
            }
        }
        done.await()
        return late.toList()
    } finally {
        dispatcher.close()
    }
}

// ---------- 3-6. 컨텍스트 전환 비용(ping-pong) ----------

fun experimentVersusPingPong() {
    val m = scaled(50_000)
    report("[3-6] 컨텍스트 전환: 두 작업이 공을 주고받기(왕복 ${m}회 = 전달 ${m * 2}회). 왕복 1회당 µs. 3회 중앙값")
    repeat(2) { pingPongThreads(scaled(2_000)); pingPongCoroutines(scaled(2_000), 1); pingPongCoroutines(scaled(2_000), 2) } // 워밍업
    val th = List(3) { pingPongThreads(m) }
    val co = List(3) { pingPongCoroutines(m, 1) }
    val co2 = List(3) { pingPongCoroutines(m, 2) }
    report("  Thread  (SynchronousQueue, 스레드 2개)           왕복 1회당 %s µs".format(fmt(median(th) * 1000 / m)))
    report("  kotlinx (Channel, 코루틴 2개, 워커 1개)         왕복 1회당 %s µs".format(fmt(median(co) * 1000 / m)))
    report("  kotlinx (Channel, 코루틴 2개, 워커 2개)         왕복 1회당 %s µs".format(fmt(median(co2) * 1000 / m)))
}

private fun pingPongThreads(m: Int): Double {
    val ping = SynchronousQueue<Int>()
    val pong = SynchronousQueue<Int>()
    val a = LibraryThreadRunner.create(Runnable { repeat(m) { ping.put(it); pong.take() } })
    val b = LibraryThreadRunner.create(Runnable { repeat(m) { ping.take(); pong.put(it) } })
    val t0 = System.nanoTime()
    a.start(); b.start()
    a.join(); b.join()
    return toMs(System.nanoTime() - t0)
}

private fun pingPongCoroutines(m: Int, workers: Int): Double {
    val executor = Executors.newFixedThreadPool(workers) { r -> Thread(r).apply { isDaemon = true } }
    val dispatcher = executor.asCoroutineDispatcher()
    try {
        val scope = CoroutineScope(dispatcher)
        val ping = Channel<Int>()
        val pong = Channel<Int>()
        val t0 = System.nanoTime()
        val a = scope.launch { repeat(m) { ping.send(it); pong.receive() } }
        val b = scope.launch { repeat(m) { ping.receive(); pong.send(it) } }
        runBlocking { joinAll(a, b) }
        return toMs(System.nanoTime() - t0)
    } finally {
        dispatcher.close()
    }
}
