package thread_coroutine.test_coroutine_senario.experiment

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import thread_coroutine.MyScope
import thread_coroutine.MyTimer
import thread_coroutine.dispatcher.MyDispatcher
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

// 2단계: 라이브러리 코루틴 vs MyCoroutine. 1단계와 같은 틀(생성/대기 중 점유/취소 반응/예외)에 스코프 취소 전파를 더했다.
// 두 쪽 모두 워커 스레드 1개짜리 디스패처를 쓴다.

private fun sleepMs() = System.getProperty("exp.sleepMs")?.toLongOrNull() ?: 10_000L

private fun withRunner(factory: () -> CoRunner, block: (CoRunner) -> Unit) {
    val runner = factory()
    try {
        block(runner)
    } finally {
        runner.close()
    }
}

private val runnerFactories: List<() -> CoRunner> = listOf({ LibraryCoroutineRunner() }, { MyCoroutineRunner() })

// ---------- 2-1. 생성 비용 ----------

private class CoCreateResult(val create: Double, val start: Double, val join: Double, val peakThreads: Int, val completed: Int)

fun experimentCoroutineCreate() {
    report("[2-1] 생성 비용: 빈 코루틴(중단점 2번) N개를 만들고(create) → 시작하고(start) → 모두 끝날 때까지(join). 5회 중앙값(ms)")
    report("      라이브러리는 launch(start = LAZY)로 생성과 시작을 나눈다. 순서를 번갈아 바꾸고 실행 직전에 GC 를 한다.")
    for (n in listOf(10_000, 100_000).map { scaled(it) }) {
        val results = runnerFactories.indices.associateWith { mutableListOf<CoCreateResult>() }
        val names = HashMap<Int, String>()
        repeat(5) { round ->
            val order = if (round % 2 == 0) runnerFactories.indices.toList() else runnerFactories.indices.reversed()
            for (i in order) {
                withRunner(runnerFactories[i]) { runner ->
                    names[i] = runner.name
                    System.gc()
                    results.getValue(i) += runCoCreate(runner, n)
                }
            }
        }
        for (i in runnerFactories.indices) {
            val rs = results.getValue(i)
            val create = median(rs.map { it.create })
            val start = median(rs.map { it.start })
            val join = median(rs.map { it.join })
            val total = create + start + join
            val bad = rs.count { it.completed != n }
            val warn = if (bad > 0) "  [경고: 완료 수가 N 과 다른 반복 ${bad}회]" else ""
            report(
                "  ${names[i]} N=%-7d create=%8s  start=%8s  join=%8s  합계=%8s  (개당 %s µs)  최대 동시 스레드=%d%s"
                    .format(n, fmt(create), fmt(start), fmt(join), fmt(total), fmt(total * 1000 / n), rs.map { it.peakThreads }.sorted()[rs.size / 2], warn)
            )
        }
    }

    report("[2-1b] 시작 전, 객체만 만들었을 때의 힙 증가량")
    val n = scaled(100_000)
    for (factory in runnerFactories) {
        withRunner(factory) { runner ->
            val before = usedHeapMb()
            val tracker = Tracker(n)
            val tasks = List(n) { runner.create(EMPTY_PLAN_FOR_EXPERIMENT, tracker) }
            val after = usedHeapMb()
            report("  ${runner.name} N=$n  힙 증가=${after - before} MB  (개당 약 ${(after - before) * 1024 * 1024 / n} 바이트)  [${tasks.size}개 생성]")
        }
    }
}

private val EMPTY_PLAN_FOR_EXPERIMENT = Plan(Kind.EMPTY)

private fun runCoCreate(runner: CoRunner, n: Int): CoCreateResult {
    val tracker = Tracker(n)
    val base = liveThreads()
    resetPeakThreads()
    val t0 = System.nanoTime()
    val tasks = List(n) { runner.create(EMPTY_PLAN_FOR_EXPERIMENT, tracker) }
    val t1 = System.nanoTime()
    tasks.forEach { it.start() }
    val t2 = System.nanoTime()
    tracker.latch.await(60, TimeUnit.SECONDS)
    val t3 = System.nanoTime()
    return CoCreateResult(toMs(t1 - t0), toMs(t2 - t1), toMs(t3 - t2), peakThreads() - base, tracker.completed.get())
}

// ---------- 2-2. 대기(delay) 중 점유하는 스레드 수와 메모리 ----------

fun experimentCoroutineSleepers() {
    val sleep = sleepMs()
    report("[2-2] 대기 중 점유: 코루틴 N개가 각각 총 ${sleep}ms delay(절반씩 2번). 늘어난 JVM 스레드 수, 대기 중 힙, 전체 시간")
    for (n in listOf(10_000, 100_000).map { scaled(it) }) {
        for (factory in runnerFactories) {
            withRunner(factory) { runner ->
                val plan = Plan(Kind.SLEEP, sleepMs = sleep)
                val tracker = Tracker(n)
                val heapBase = usedHeapMb()
                val threadsBefore = Thread.getAllStackTraces().keys.toSet()
                val base = liveThreads()
                resetPeakThreads()
                val t0 = System.nanoTime()
                val tasks = List(n) { runner.create(plan, tracker) }
                tasks.forEach { it.start() }
                val allStarted = System.nanoTime()
                Thread.sleep(minOf(500L, sleep / 4)) // 모두 delay 에 들어가기를 잠시 기다린다
                val extra = liveThreads() - base
                val newThreads = (Thread.getAllStackTraces().keys - threadsBefore).map { it.name }.sorted()
                val peak = peakThreads() - base
                val heapWaiting = usedHeapMb() - heapBase
                val finished = tracker.latch.await(sleep + 60_000, TimeUnit.MILLISECONDS)
                val total = System.nanoTime()
                val startedMs = toMs(allStarted - t0)
                val warn = buildString {
                    if (!finished || tracker.completed.get() != n) append("  [경고: 완료 ${tracker.completed.get()}/$n]")
                    if (startedMs > sleep) append("  [경고: 시작이 delay 보다 오래 걸림]")
                }
                report(
                    "  ${runner.name} N=%-7d 늘어난 스레드=%-3d 최대 동시=%-3d 대기 중 힙 증가=%5d MB  시작 완료까지=%8s ms  전체=%8s ms  (순수 대기 ${sleep}ms 대비 초과 %s ms)%s"
                        .format(n, extra, peak, heapWaiting, fmt(startedMs), fmt(toMs(total - t0)), fmt(toMs(total - t0) - sleep), warn)
                )
                report("      측정 구간에 새로 보인 스레드: ${if (newThreads.size <= 10) newThreads.toString() else "${newThreads.size}개"}")
            }
        }
    }
}

// ---------- 2-3. 취소 반응 속도: delay 중 ----------

fun experimentCoroutineCancelSleeping() {
    report("[2-3] 취소 반응 속도(delay 중): cancel() 호출 시점 → 완료 콜백이 불린 시점. 20회 중앙값 / 최댓값(ms)")
    val trials = 20
    for (factory in runnerFactories) {
        withRunner(factory) { runner ->
            val latencies = mutableListOf<Double>()
            var bad = 0
            repeat(trials) {
                val tracker = Tracker(1)
                val task = runner.create(Plan(Kind.SLEEP, sleepMs = 20_000), tracker)
                task.start()
                Thread.sleep(50) // delay 에 들어가기를 기다린다
                val t0 = System.nanoTime()
                task.cancel()
                if (tracker.latch.await(2, TimeUnit.SECONDS) && tracker.failed.get() == 1) {
                    latencies += toMs(tracker.lastDoneAt - t0)
                } else {
                    bad++
                }
            }
            val text = if (latencies.isEmpty()) "한 번도 취소로 끝나지 않음" else "중앙값=%7s  최대=%7s".format(fmt(median(latencies)), fmt(latencies.max()))
            report("  ${runner.name} cancel()  $text" + if (bad > 0) "  [경고: 취소로 끝나지 않은 반복 ${bad}회]" else "")
        }
    }
}

// ---------- 2-4. 취소 반응 속도: 바쁜 루프 ----------

fun experimentCoroutineCancelBusy() {
    report("[2-4] 취소 반응(바쁜 루프): 500ms 안에 멈췄는지 / 멈췄다면 몇 ms 걸렸는지")
    report("      확인하는 루프는 20회, 확인 안 하는 루프는 3회 반복. 확인하는 쪽은 중앙값/최대(ms).")
    for (factory in runnerFactories) {
        withRunner(factory) { runner ->
            coBusyReport(runner, "취소 확인 O", Kind.BUSY_CHECK, 20)
            coBusyReport(runner, "취소 확인 X", Kind.BUSY_NOCHECK, 3)
        }
    }
}

private fun coBusyReport(runner: CoRunner, label: String, kind: Kind, trials: Int) {
    val results = List(trials) { coBusyTrial(runner, kind) }
    val stopped = results.filterNotNull()
    val text = if (stopped.isEmpty()) "${trials}회 모두 500ms 안에 멈추지 않음"
    else "멈춤 ${stopped.size}/${trials}회  중앙값=${fmt(median(stopped))}  최대=${fmt(stopped.max())}"
    report("  ${runner.name} $label → $text")
}

private fun coBusyTrial(runner: CoRunner, kind: Kind): Double? {
    val plan = Plan(kind)
    val tracker = Tracker(1)
    val task = runner.create(plan, tracker)
    task.start()
    Thread.sleep(50)
    val t0 = System.nanoTime()
    task.cancel()
    val stopped = tracker.latch.await(500, TimeUnit.MILLISECONDS)
    val result = if (stopped) toMs(tracker.lastDoneAt - t0) else null
    plan.safety.set(true) // 못 멈춘 루프를 풀어 준다
    tracker.latch.await(5, TimeUnit.SECONDS)
    return result
}

// ---------- 2-5. 예외 ----------

fun experimentCoroutineException() {
    report("[2-5] 예외: 코루틴이 예외를 던졌을 때 완료 콜백이 1.5초 안에 불리는가, 어떤 결과로 끝나는가")
    for (factory in runnerFactories) {
        withRunner(factory) { runner ->
            val tracker = Tracker(1)
            runner.create(Plan(Kind.THROW), tracker).start()
            val done = tracker.latch.await(1500, TimeUnit.MILLISECONDS)
            report("  ${runner.name} 완료 콜백 도착=$done  실패 수=${tracker.failed.get()}  예외=${tracker.lastFailure?.javaClass?.simpleName}")
        }
    }
}

// ---------- 2-6. 스코프 취소 전파 ----------

fun experimentCoroutineScopeCancel() {
    val sleep = 60_000L
    report("[2-6] 스코프 취소 전파: 부모 스코프 안에 자식 K개가 delay 중일 때 부모를 취소 → 부모가 끝날 때까지(자식 전부 정리) 걸린 시간(ms)")
    report("      워밍업 3회(결과 버림) 후 11회 반복, 라이브러리/MyCoroutine 실행 순서를 번갈아 바꾼다. 중앙값 / 최소 / 최대.")
    repeat(3) {
        libraryScopeCancel(scaled(2_000), sleep)
        myScopeCancel(scaled(2_000), sleep)
    }
    for (k in listOf(1_000, 10_000).map { scaled(it) }) {
        val lib = mutableListOf<Double?>()
        val my = mutableListOf<Double?>()
        repeat(11) { round ->
            if (round % 2 == 0) {
                lib += libraryScopeCancel(k, sleep); my += myScopeCancel(k, sleep)
            } else {
                my += myScopeCancel(k, sleep); lib += libraryScopeCancel(k, sleep)
            }
        }
        report(scopeLine("kotlinx    ", k, lib))
        report(scopeLine("MyCoroutine", k, my))
    }
}

private fun scopeLine(name: String, k: Int, results: List<Double?>): String {
    val ok = results.filterNotNull()
    if (ok.isEmpty()) return "  $name K=$k 한 번도 10초 안에 끝나지 않음"
    return "  $name K=%-6d 중앙값=%8s  최소=%8s  최대=%8s%s".format(k, fmt(median(ok)), fmt(ok.min()), fmt(ok.max()), failNote(results))
}

private fun failNote(results: List<Double?>): String {
    val failed = results.count { it == null }
    return if (failed > 0) "  [경고: 10초 안에 끝나지 않은 반복 ${failed}회]" else ""
}

private fun libraryScopeCancel(k: Int, sleep: Long): Double? {
    val executor = Executors.newSingleThreadExecutor { r -> Thread(r).apply { isDaemon = true } }
    val dispatcher = executor.asCoroutineDispatcher()
    try {
        val parent = Job()
        val scope = CoroutineScope(dispatcher + parent)
        val started = CountDownLatch(k)
        repeat(k) {
            scope.launch {
                started.countDown()
                delay(sleep)
            }
        }
        started.await()
        val t0 = System.nanoTime()
        parent.cancel()
        val finished = runBlocking {
            kotlinx.coroutines.withTimeoutOrNull(10_000) { parent.join(); true }
        }
        return if (finished == true) toMs(System.nanoTime() - t0) else null
    } finally {
        dispatcher.close()
    }
}

private fun myScopeCancel(k: Int, sleep: Long): Double? {
    val dispatcher = MyDispatcher()
    try {
        val scope = MyScope(dispatcher)
        val launched = CountDownLatch(1)
        val endedAt = AtomicLong(0)
        val runner = Thread {
            scope.run { sc ->
                repeat(k) { sc.launch { c -> MyTimer.schedule(sleep / 2, c, 1) } }
                launched.countDown()
                0
            }
            endedAt.set(System.nanoTime())
        }.apply { isDaemon = true; start() }
        launched.await()
        Thread.sleep(300) // 자식들이 delay 에 들어가기를 기다린다
        val t0 = System.nanoTime()
        scope.cancel()
        runner.join(10_000)
        return if (endedAt.get() != 0L) toMs(endedAt.get() - t0) else null
    } finally {
        dispatcher.close()
    }
}
