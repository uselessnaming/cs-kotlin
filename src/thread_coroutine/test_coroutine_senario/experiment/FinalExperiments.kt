package thread_coroutine.test_coroutine_senario.experiment

import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import thread_coroutine.MyCoroutine
import thread_coroutine.MyScope
import thread_coroutine.MyTimer
import thread_coroutine.dispatcher.MyDispatcher
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.LongAdder
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.random.Random

// 마지막 단계(5단계). 앞 단계에서 드러난 시험 설계 허점을 고친 재측정(5-1, 5-2)과 새 시험(5-3 ~ 5-6).
// 대상: 라이브러리 Thread / MyThread / kotlinx / MyCoroutine. 코루틴은 따로 말하지 않으면 워커 스레드 1개 디스패처.

private fun finSleepMs() = System.getProperty("exp.sleepMs")?.toLongOrNull() ?: 10_000L

private fun finThreadMax() = System.getProperty("exp.threadMax")?.toIntOrNull() ?: 10_000

private fun daemonExecutor(workers: Int) = Executors.newFixedThreadPool(workers) { r -> Thread(r).apply { isDaemon = true } }

private fun finStats(values: List<Double>): String =
    "중앙값=%7s  평균=%7s  최대=%7s".format(fmt(median(values)), fmt(values.average()), fmt(values.max()))

// ---------- 5-1. 취소 반응(대기 중) 재측정: 취소 시점을 무작위로 ----------

fun experimentFinalCancelSleeping() {
    val trials = 40
    val delays = List(trials) { 50L + Random.nextLong(100) } // 모든 대상이 같은 무작위 취소 시점을 쓴다(50~149ms)
    report("[5-1] 취소 반응(대기 중) 재측정: 시작 후 50~149ms 사이 무작위 시점에 취소. ${trials}회. 취소 요청 → 실제로 끝난 시점(ms)")
    report("      4-3 은 취소를 항상 50ms 에 걸어서 sleep 조각 경계와 겹쳤다. 이번에는 시점이 무작위라 MyThread 의 기대 평균은 조각 길이의 절반 근처여야 한다.")
    val thread = delays.map { finThreadInterrupt(it) }
    report("  Thread      interrupt()                 ${finStats(thread)}")
    for (slice in listOf(10L, 100L)) {
        val r = delays.map { finMyThreadFlag(slice, it) }
        report("  MyThread    플래그 + sleep ${slice}ms 조각 ${finStats(r)}   (기대 평균 ≈ ${slice / 2}ms)")
    }
    val kot = delays.mapNotNull { finCoCancel({ LibraryCoroutineRunner() }, it) }
    report("  kotlinx     cancel()                    ${if (kot.isEmpty()) "취소로 끝난 적 없음" else finStats(kot)}")
    val my = delays.mapNotNull { finCoCancel({ MyCoroutineRunner() }, it) }
    report("  MyCoroutine cancel()                    ${if (my.isEmpty()) "취소로 끝난 적 없음" else finStats(my)}")
}

private fun finThreadInterrupt(delayMs: Long): Double {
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
    Thread.sleep(delayMs)
    val t0 = System.nanoTime()
    handle.interrupt()
    handle.join()
    return toMs(endedAt.get() - t0)
}

private fun finMyThreadFlag(sliceMs: Long, delayMs: Long): Double {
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
    Thread.sleep(delayMs)
    val t0 = System.nanoTime()
    flag.cancelled = true
    handle.join()
    return toMs(endedAt.get() - t0)
}

private fun finCoCancel(newRunner: () -> CoRunner, delayMs: Long): Double? {
    val runner = newRunner()
    try {
        val tracker = Tracker(1)
        val task = runner.create(Plan(Kind.SLEEP, sleepMs = 20_000), tracker)
        task.start()
        Thread.sleep(delayMs)
        val t0 = System.nanoTime()
        task.cancel()
        return if (tracker.latch.await(2, TimeUnit.SECONDS) && tracker.failed.get() == 1) toMs(tracker.lastDoneAt - t0) else null
    } finally {
        runner.close()
    }
}

// ---------- 5-2. 타이머 정확도 재측정: 대기 1번당 늦음 ----------

fun experimentFinalTimer() {
    val n = scaled(2_000)
    val wait = 100L
    report("[5-2] 타이머 정확도 재측정: 작업 ${n}개가 동시에 ${wait}ms 대기를 2번 연속. '대기 1번당 (실제 시간 - ${wait}ms)'(ms). 대기 ${n * 2}번의 분포")
    report("      4-5 는 MyCoroutine 만 대기를 2번 해서 불리했다. 이번에는 네 대상 모두 100ms 대기 2번이고 대기마다 따로 잰다.")
    repeat(2) {
        finTimerThreads(LibraryThreadRunner, scaled(200), wait)
        finTimerKotlinx(scaled(200), wait)
        finTimerMyCoroutine(scaled(200), wait)
    }
    val rows = listOf(
        "Thread     " to finTimerThreads(LibraryThreadRunner, n, wait),
        "MyThread   " to finTimerThreads(MyThreadRunner, n, wait),
        "kotlinx    " to finTimerKotlinx(n, wait),
        "MyCoroutine" to finTimerMyCoroutine(n, wait),
    )
    for ((name, late) in rows) {
        val s = late.sorted()
        report("  $name 중앙값=%7s  99%%=%7s  최대=%7s".format(fmt(median(late)), fmt(s[minOf(s.size - 1, (s.size * 0.99).toInt())]), fmt(late.max())))
    }
}

private fun finTimerThreads(runner: Runner, n: Int, wait: Long): List<Double> {
    val late = DoubleArray(n * 2)
    val done = CountDownLatch(n)
    val handles = List(n) { i ->
        runner.create(Runnable {
            repeat(2) { k ->
                val t0 = System.nanoTime()
                Thread.sleep(wait)
                late[i * 2 + k] = toMs(System.nanoTime() - t0) - wait
            }
            done.countDown()
        })
    }
    handles.forEach { it.start() }
    done.await()
    handles.forEach { it.join() }
    return late.toList()
}

private fun finTimerKotlinx(n: Int, wait: Long): List<Double> {
    val executor = daemonExecutor(1)
    val dispatcher = executor.asCoroutineDispatcher()
    try {
        val late = DoubleArray(n * 2)
        val done = CountDownLatch(n)
        val scope = CoroutineScope(dispatcher)
        repeat(n) { i ->
            scope.launch {
                repeat(2) { k ->
                    val t0 = System.nanoTime()
                    delay(wait)
                    late[i * 2 + k] = toMs(System.nanoTime() - t0) - wait
                }
                done.countDown()
            }
        }
        done.await()
        return late.toList()
    } finally {
        dispatcher.close()
    }
}

// MyCoroutine 은 중단점이 2번이다. awaitValue 가 불릴 때마다 직전 대기의 늦음을 기록한다(마지막 대기는 완료 콜백에서).
private fun finTimerMyCoroutine(n: Int, wait: Long): List<Double> {
    val dispatcher = MyDispatcher()
    try {
        val late = DoubleArray(n * 2)
        val calls = IntArray(n)
        val lastStart = LongArray(n)
        val done = CountDownLatch(n)
        val coroutines = List(n) { i ->
            val completion = object : Continuation<Int?> {
                override val context = EmptyCoroutineContext
                override fun resumeWith(result: Result<Int?>) {
                    late[i * 2 + 1] = toMs(System.nanoTime() - lastStart[i]) - wait
                    done.countDown()
                }
            }
            MyCoroutine(dispatcher, completion) { c ->
                val now = System.nanoTime()
                val k = calls[i]++
                if (k == 1) late[i * 2] = toMs(now - lastStart[i]) - wait
                lastStart[i] = now
                MyTimer.schedule(wait, c, 1)
            }
        }
        coroutines.forEach { it.start() }
        done.await()
        return late.toList()
    } finally {
        dispatcher.close()
    }
}

// ---------- 5-3. 규모 시험 ----------

fun experimentFinalScale() {
    val sleep = finSleepMs()
    report("[5-3] 규모 시험(코루틴): 작업 N개가 각각 ${sleep}ms 대기. 힙 증가(MB), 작업 1개당 바이트, 시작 완료까지, 전체. 최대 힙=${Runtime.getRuntime().maxMemory() / 1024 / 1024}MB")
    report("      힙이 모자라면 OutOfMemoryError 로 실패한 줄이 나온다. 스레드는 3-1, 4-1 에서 이미 한계(-Dexp.threadMax)까지 봤으므로 여기서는 뺀다.")
    for (n in listOf(100_000, 300_000, 1_000_000).map { scaled(it) }) {
        finScale("kotlinx    ", { LibraryCoroutineRunner() }, n, sleep)
        finScale("MyCoroutine", { MyCoroutineRunner() }, n, sleep)
    }
}

private fun finScale(name: String, newRunner: () -> CoRunner, n: Int, sleep: Long) {
    var runner: CoRunner? = null
    try {
        System.gc()
        val heapBase = usedHeapMb()
        runner = newRunner()
        val tracker = Tracker(n)
        val plan = Plan(Kind.SLEEP, sleepMs = sleep)
        val t0 = System.nanoTime()
        val tasks = List(n) { runner.create(plan, tracker) }
        tasks.forEach { it.start() }
        val startedMs = toMs(System.nanoTime() - t0)
        Thread.sleep(minOf(500L, sleep / 4))
        val heap = usedHeapMb() - heapBase
        val finished = tracker.latch.await(sleep + 120_000, TimeUnit.MILLISECONDS)
        val total = toMs(System.nanoTime() - t0)
        val warn = if (!finished || tracker.completed.get() != n) "  [경고: 완료 ${tracker.completed.get()}/$n]" else ""
        report("  $name N=%-8d 힙=%5d MB  작업당=%5d B  시작 완료까지=%9s ms  전체=%9s ms%s".format(n, heap, heap * 1024 * 1024 / n, fmt(startedMs), fmt(total), warn))
    } catch (e: Throwable) {
        report("  $name N=$n  실패: ${e.javaClass.simpleName}: ${e.message}")
    } finally {
        runner?.close()
        System.gc()
    }
}

// ---------- 5-4. 블로킹 함정 ----------

private val BLOCK_GAP_MS = System.getProperty("exp.blockGapMs")?.toLongOrNull() ?: 20L // 희생 시작 → 방해 시작 간격

fun experimentFinalBlocking() {
    val trials = 5
    report("[5-4] 블로킹 함정: 워커 1개 디스패처에서 '희생 코루틴'이 50ms 대기를 2번 하는 동안 다른 코루틴이 500ms 동안 스레드를 막으면(Thread.sleep) 희생 코루틴은 언제 끝나는가")
    report("      희생 코루틴 시작 → 20ms 뒤 방해 코루틴 시작(방해는 첫 중단점에서 한 번만 500ms 막는다). 희생이 끝날 때까지의 시간(ms), ${trials}회 중앙값.")
    report("      기대: 정상 ≈ 100, 블로킹 ≈ 570(방해 시작 ~20 + 막는 500 + 희생의 두 번째 대기 50), 분리 ≈ 100. 방해 시작 시점은 희생의 첫 대기(50ms) 안에 들어와야 한다.")
    for ((label, mode) in listOf("정상(방해가 비블로킹 대기)" to 0, "블로킹(같은 디스패처에서 Thread.sleep)" to 1, "분리(방해를 별도 디스패처로)" to 2)) {
        val kot = List(trials) { finBlockKotlinx(mode) }
        val my = List(trials) { finBlockMyCoroutine(mode) }
        report("  %-34s kotlinx=%8s  MyCoroutine=%8s".format(label, fmt(median(kot)), fmt(median(my))))
    }
}

// mode 0: 방해가 delay(500), 1: 방해가 Thread.sleep(500) (같은 디스패처), 2: 방해가 Thread.sleep(500) (별도 디스패처)
private fun finBlockKotlinx(mode: Int): Double {
    val main = daemonExecutor(1)
    val other = daemonExecutor(1)
    val mainDispatcher = main.asCoroutineDispatcher()
    val otherDispatcher = other.asCoroutineDispatcher()
    try {
        val scope = CoroutineScope(mainDispatcher + SupervisorJob() + CoroutineExceptionHandler { _, _ -> })
        val done = CountDownLatch(1)
        val endedAt = AtomicLong(0)
        val t0 = System.nanoTime()
        scope.launch {
            delay(50)
            delay(50)
            endedAt.set(System.nanoTime())
            done.countDown()
        }
        Thread.sleep(BLOCK_GAP_MS)
        when (mode) {
            0 -> scope.launch { delay(500) }
            1 -> scope.launch { Thread.sleep(500) }
            else -> scope.launch(otherDispatcher) { Thread.sleep(500) }
        }
        done.await(10, TimeUnit.SECONDS)
        return toMs(endedAt.get() - t0)
    } finally {
        mainDispatcher.close()
        otherDispatcher.close()
    }
}

private fun finBlockMyCoroutine(mode: Int): Double {
    val main = MyDispatcher()
    val other = MyDispatcher()
    try {
        val done = CountDownLatch(1)
        val endedAt = AtomicLong(0)
        val victim = MyCoroutine(main, object : Continuation<Int?> {
            override val context = EmptyCoroutineContext
            override fun resumeWith(result: Result<Int?>) {
                endedAt.set(System.nanoTime())
                done.countDown()
            }
        }) { c -> MyTimer.schedule(50, c, 1) } // 50ms × 2번
        val noop = object : Continuation<Int?> {
            override val context = EmptyCoroutineContext
            override fun resumeWith(result: Result<Int?>) {}
        }
        var blockerCalls = 0
        val blocker = MyCoroutine(if (mode == 2) other else main, noop) { c ->
            val first = blockerCalls++ == 0
            if (mode == 0) MyTimer.schedule(250, c, 1) // 250ms × 2번 = 500ms (막지 않는 대기)
            else {
                if (first) Thread.sleep(500) // 첫 중단점에서만 한 번 막는다
                c.resumeWith(Result.success(1))
            }
        }
        val t0 = System.nanoTime()
        victim.start()
        Thread.sleep(BLOCK_GAP_MS)
        blocker.start()
        done.await(10, TimeUnit.SECONDS)
        return toMs(endedAt.get() - t0)
    } finally {
        main.close()
        other.close()
    }
}

// ---------- 5-5. 한 작업이 실패하면 형제 작업은? ----------

fun experimentFinalSiblings() {
    report("[5-5] 형제 작업의 운명: 형제 하나가 오래 대기하는 중에 다른 작업이 예외를 던지면 형제는 어떻게 되는가 (300ms 뒤 상태)")
    val previous = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { _, _ -> }
    try {
        for (runner in listOf(LibraryThreadRunner, MyThreadRunner)) {
            val survived = AtomicBoolean(false)
            val sibling = runner.create(Runnable {
                Thread.sleep(600)
                survived.set(true)
            })
            val bad = runner.create(Runnable { throw IllegalStateException("boom") })
            sibling.start()
            bad.start()
            Thread.sleep(800)
            report("  ${runner.name}  형제가 영향 없이 끝까지 실행됨=${survived.get()}  (스레드는 서로 독립이다)")
        }
    } finally {
        Thread.setDefaultUncaughtExceptionHandler(previous)
    }
    for (supervisor in listOf(false, true)) {
        report("  kotlinx     부모=${if (supervisor) "SupervisorJob" else "Job"}  ${finSiblingKotlinx(supervisor)}")
    }
    report("  MyCoroutine 부모=MyScope           ${finSiblingMyScope()}")
}

private fun finSiblingKotlinx(supervisor: Boolean): String {
    val executor = daemonExecutor(1)
    val dispatcher = executor.asCoroutineDispatcher()
    val parent: Job = if (supervisor) SupervisorJob() else Job()
    try {
        val scope = CoroutineScope(dispatcher + parent + CoroutineExceptionHandler { _, _ -> })
        val sibling = scope.launch { delay(10_000) }
        scope.launch { throw IllegalStateException("boom") }
        Thread.sleep(300)
        return "형제 취소됨=${sibling.isCancelled}  부모 취소됨=${parent.isCancelled}"
    } finally {
        parent.cancel()
        dispatcher.close()
    }
}

private fun finSiblingMyScope(): String {
    val dispatcher = MyDispatcher()
    try {
        val scope = MyScope(dispatcher)
        val finished = CountDownLatch(1)
        var result: Result<Int?>? = null
        var sibling: MyCoroutine? = null
        val t0 = System.nanoTime()
        val runner = Thread {
            result = scope.run { s ->
                sibling = s.launch { c -> MyTimer.schedule(5_000, c, 1) } // 5초 × 2번
                s.launch { _ -> throw IllegalStateException("boom") }
                0
            }
            finished.countDown()
        }
        runner.isDaemon = true
        runner.start()
        val returned = finished.await(3, TimeUnit.SECONDS)
        val ms = toMs(System.nanoTime() - t0)
        val cancelled = sibling?.causeProbe() != null
        return "scope.run 이 3초 안에 반환=$returned (${fmt(ms)}ms)  형제 취소됨=$cancelled  결과=${result?.let { r -> r.exceptionOrNull()?.javaClass?.simpleName ?: "Success" }}"
    } finally {
        dispatcher.close()
    }
}

// ---------- 5-6. CPU 바운드 처리량 ----------

private const val CPU_ITERATIONS = 1_000_000

// 입력마다 결과가 달라지는 계산(JIT 가 지우지 못하게). 순서와 상관없이 합이 같다.
private fun cpuWork(seed: Int): Long {
    var x = seed.toLong() * 6364136223846793005L + 1442695040888963407L
    var s = 0L
    for (i in 0 until CPU_ITERATIONS) {
        x = x * 6364136223846793005L + 1442695040888963407L
        s += x ushr 33
    }
    return s
}

fun experimentFinalCpu() {
    val tasks = scaled(1_000)
    val cores = Runtime.getRuntime().availableProcessors()
    report("[5-6] CPU 바운드 처리량: 같은 계산 ${tasks}개(각 약 ${CPU_ITERATIONS / 1000}k 회 반복)를 처리하는 데 걸린 전체 시간(ms). 3회 중앙값. 코어 수=$cores")
    report("      코루틴은 CPU 계산을 빠르게 해 주지 않는다는 가설을 확인하는 시험이다. 모든 대상의 결과 합이 기준값과 같은지도 확인한다(다르면 [불일치]).")
    repeat(2) { cpuWork(it) } // 워밍업
    var expected = 0L
    val t0 = System.nanoTime()
    for (i in 0 until tasks) expected += cpuWork(i)
    val baseline = toMs(System.nanoTime() - t0)
    report("  기준: 반복문 1개 스레드(작업 전환 없음)                    %9s ms".format(fmt(baseline)))
    val workerCounts = listOf(1, cores).distinct()
    for (w in workerCounts) {
        cpuLine("라이브러리 스레드풀   워커 $w", expected) { finCpuPool(tasks, w) }
        cpuLine("kotlinx              워커 $w", expected) { finCpuKotlinx(tasks, w) }
        cpuLine("MyCoroutine(디스패처 $w 개)", expected) { finCpuMyCoroutine(tasks, w) }
    }
    if (tasks <= finThreadMax()) {
        cpuLine("Thread 작업마다 1개(전부 동시)", expected) { finCpuRawThreads(LibraryThreadRunner, tasks) }
        cpuLine("MyThread 작업마다 1개(전부 동시)", expected) { finCpuRawThreads(MyThreadRunner, tasks) }
    } else {
        report("  스레드 작업마다 1개: 건너뜀(threadMax 초과)")
    }
}

private fun cpuLine(label: String, expected: Long, run: () -> Pair<Double, Long>) {
    val results = List(3) { System.gc(); run() }
    val wrong = results.count { it.second != expected }
    val note = if (wrong > 0) "  [불일치 ${wrong}/3회]" else ""
    report("  %-40s %9s ms%s".format(label, fmt(median(results.map { it.first })), note))
}

private fun finCpuPool(tasks: Int, workers: Int): Pair<Double, Long> {
    val executor = daemonExecutor(workers)
    try {
        val sum = LongAdder()
        val done = CountDownLatch(tasks)
        val t0 = System.nanoTime()
        for (i in 0 until tasks) executor.execute { sum.add(cpuWork(i)); done.countDown() }
        done.await()
        return toMs(System.nanoTime() - t0) to sum.sum()
    } finally {
        executor.shutdownNow()
    }
}

private fun finCpuKotlinx(tasks: Int, workers: Int): Pair<Double, Long> {
    val executor = daemonExecutor(workers)
    val dispatcher = executor.asCoroutineDispatcher()
    try {
        val sum = LongAdder()
        val done = CountDownLatch(tasks)
        val scope = CoroutineScope(dispatcher)
        val t0 = System.nanoTime()
        for (i in 0 until tasks) scope.launch { sum.add(cpuWork(i)); done.countDown() }
        done.await()
        return toMs(System.nanoTime() - t0) to sum.sum()
    } finally {
        dispatcher.close()
    }
}

private fun finCpuMyCoroutine(tasks: Int, workers: Int): Pair<Double, Long> {
    val dispatchers = List(workers) { MyDispatcher() }
    try {
        val sum = LongAdder()
        val done = CountDownLatch(tasks)
        val coroutines = List(tasks) { i ->
            val completion = object : Continuation<Int?> {
                override val context = EmptyCoroutineContext
                override fun resumeWith(result: Result<Int?>) = done.countDown()
            }
            var calls = 0
            // 중단점이 2번이라 awaitValue 가 2번 불린다. 계산은 첫 번째에서만 한다.
            MyCoroutine(dispatchers[i % workers], completion) { c ->
                if (calls++ == 0) sum.add(cpuWork(i))
                c.resumeWith(Result.success(1))
            }
        }
        val t0 = System.nanoTime()
        coroutines.forEach { it.start() }
        done.await()
        return toMs(System.nanoTime() - t0) to sum.sum()
    } finally {
        dispatchers.forEach { it.close() }
    }
}

private fun finCpuRawThreads(runner: Runner, tasks: Int): Pair<Double, Long> {
    val sum = LongAdder()
    val t0 = System.nanoTime()
    val handles = List(tasks) { i -> runner.create(Runnable { sum.add(cpuWork(i)) }) }
    handles.forEach { it.start() }
    handles.forEach { it.join() }
    return toMs(System.nanoTime() - t0) to sum.sum()
}
