package thread_coroutine.test_coroutine_senario.experiment

import thread_coroutine.thread.MyThread
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

// ---------- 같은 시나리오를 Thread 와 MyThread 에 똑같이 적용하기 위한 얇은 어댑터 ----------

interface Handle {
    fun start()
    fun join()

    // MyThread 에는 interrupt 가 없다. 지원하지 않으면 false.
    fun interrupt(): Boolean
}

interface Runner {
    val name: String
    fun create(task: Runnable): Handle
}

object LibraryThreadRunner : Runner {
    override val name = "Thread  "
    override fun create(task: Runnable): Handle {
        val thread = Thread(task)
        return object : Handle {
            override fun start() = thread.start()
            override fun join() = thread.join()
            override fun interrupt(): Boolean {
                thread.interrupt()
                return true
            }
        }
    }
}

object MyThreadRunner : Runner {
    override val name = "MyThread"
    override fun create(task: Runnable): Handle {
        val thread = MyThread(task)
        return object : Handle {
            override fun start() = thread.start()
            override fun join() = thread.join()
            override fun interrupt(): Boolean = false
        }
    }
}

private val runners = listOf(LibraryThreadRunner, MyThreadRunner)

class CancelFlag {
    @Volatile
    var cancelled = false
}

// ---------- 1-1. 생성 비용 ----------

private class CreateResult(val create: Double, val start: Double, val join: Double, val peakThreads: Int)

fun experimentThreadCreate() {
    report("[1-1] 생성 비용: 빈 작업 N개를 만들고(create) → 시작하고(start) → 모두 끝날 때까지(join). 5회 중앙값(ms)")
    report("      매 반복마다 Thread/MyThread 실행 순서를 번갈아 바꾸고, 실행 직전에 GC 를 한다. '최대 동시'는 실행 중 동시에 살아 있던 JVM 스레드 수.")
    repeat(3) { for (r in runners) runCreate(r, scaled(200)) } // 워밍업(결과 버림)

    for (n in listOf(1_000, 5_000, 10_000).map { scaled(it) }) {
        val results = runners.associateWith { mutableListOf<CreateResult>() }
        repeat(5) { round ->
            val order = if (round % 2 == 0) runners else runners.reversed()
            for (runner in order) {
                System.gc() // 앞 실행이 남긴 쓰레기의 영향을 줄인다(시간에는 포함되지 않는다)
                results.getValue(runner) += runCreate(runner, n)
            }
        }
        for (runner in runners) {
            val rs = results.getValue(runner)
            val create = median(rs.map { it.create })
            val start = median(rs.map { it.start })
            val join = median(rs.map { it.join })
            val peak = rs.map { it.peakThreads }.sorted()[rs.size / 2]
            val total = create + start + join
            report(
                "  ${runner.name} N=%-6d create=%8s  start=%8s  join=%8s  합계=%8s  (개당 %s µs)  최대 동시 스레드=%d"
                    .format(n, fmt(create), fmt(start), fmt(join), fmt(total), fmt(total * 1000 / n), peak)
            )
        }
    }

    report("[1-1b] 객체만 만들었을 때의 힙 증가량(MB). start 는 하지 않는다.")
    val n = scaled(10_000)
    for (runner in runners) {
        val before = usedHeapMb()
        val handles = List(n) { runner.create(Runnable { }) }
        val after = usedHeapMb()
        report("  ${runner.name} N=$n  힙 증가=${after - before} MB  (개당 약 ${(after - before) * 1024 / n} KB)  [${handles.size}개 생성]")
    }
}

private fun runCreate(runner: Runner, n: Int): CreateResult {
    val base = liveThreads()
    resetPeakThreads()
    val t0 = System.nanoTime()
    val handles = List(n) { runner.create(Runnable { }) }
    val t1 = System.nanoTime()
    handles.forEach { it.start() }
    val t2 = System.nanoTime()
    handles.forEach { it.join() }
    val t3 = System.nanoTime()
    return CreateResult(toMs(t1 - t0), toMs(t2 - t1), toMs(t3 - t2), peakThreads() - base)
}

// ---------- 1-2. 대기(sleep) 중 점유하는 스레드 수 ----------

// 대기 시간은 "모든 작업을 시작하는 데 걸리는 시간"보다 충분히 길어야 한다.
// 그렇지 않으면 먼저 시작한 스레드가 깨어나 끝나 버려서, 마지막 작업이 시작된 시점에는 N 개가 동시에 살아 있지 않다.
// 기본 10초. 바꾸려면 VM 옵션에 -Dexp.sleepMs=3000 처럼 준다.
fun experimentThreadSleepers() {
    val sleepMs = System.getProperty("exp.sleepMs")?.toLongOrNull() ?: 10_000L
    report("[1-2] 대기 중 점유: 작업 N개가 각각 ${sleepMs}ms 동안 Thread.sleep. 모든 작업이 시작된 시점의 JVM 스레드 수와 전체 소요 시간")
    for (n in listOf(1_000, 5_000, 10_000).map { scaled(it) }) {
        for (runner in runners) {
            val ready = CountDownLatch(n)
            val base = liveThreads()
            resetPeakThreads()
            val t0 = System.nanoTime()
            try {
                val handles = List(n) {
                    runner.create(Runnable {
                        ready.countDown()
                        Thread.sleep(sleepMs)
                    })
                }
                handles.forEach { it.start() }
                ready.await()
                val allStarted = System.nanoTime()
                val extra = liveThreads() - base
                val peak = peakThreads() - base
                handles.forEach { it.join() }
                val total = System.nanoTime()
                val startedMs = toMs(allStarted - t0)
                val warn = if (startedMs > sleepMs) "  [경고: 시작이 sleep 보다 오래 걸려 일부가 이미 끝남 → 스레드 수가 N 보다 작을 수 있음]" else ""
                report(
                    "  ${runner.name} N=%-6d 시작 완료 시점의 늘어난 스레드=%-6d 최대 동시=%-6d 모두 시작까지=%8s ms  전체=%8s ms  (순수 대기 ${sleepMs}ms 대비 초과 %s ms)%s"
                        .format(n, extra, peak, fmt(startedMs), fmt(toMs(total - t0)), fmt(toMs(total - t0) - sleepMs), warn)
                )
            } catch (e: Throwable) {
                report("  ${runner.name} N=$n  실패: ${e.javaClass.simpleName}: ${e.message}")
                Thread.sleep(sleepMs + 500) // 이미 시작된 스레드가 끝나기를 기다린다
            }
        }
    }
}

// ---------- 1-3. 취소 반응 속도: sleep 중 ----------

fun experimentThreadCancelSleeping() {
    report("[1-3] 취소 반응 속도(sleep 중): 취소 요청 시점 → 작업이 실제로 끝난 시점. 20회 중앙값 / 최댓값(ms)")
    val trials = 20
    for (runner in runners) {
        if (runner.create(Runnable { }).interrupt()) {
            val latencies = List(trials) { sleepCancelTrial(runner, useInterrupt = true, sliceMs = 0) }
            report("  ${runner.name} interrupt()            중앙값=%7s  최대=%7s".format(fmt(median(latencies)), fmt(latencies.max())))
        } else {
            report("  ${runner.name} interrupt()            지원하지 않음(MyThread 에는 interrupt 가 없다)")
        }
        for (slice in listOf(10L, 100L)) {
            val latencies = List(trials) { sleepCancelTrial(runner, useInterrupt = false, sliceMs = slice) }
            report("  ${runner.name} 플래그 + ${slice}ms 조각 sleep  중앙값=%7s  최대=%7s".format(fmt(median(latencies)), fmt(latencies.max())))
        }
    }
}

private fun sleepCancelTrial(runner: Runner, useInterrupt: Boolean, sliceMs: Long): Double {
    val flag = CancelFlag()
    val ready = CountDownLatch(1)
    val endedAt = AtomicLong(0)
    val handle = runner.create(Runnable {
        ready.countDown()
        try {
            if (useInterrupt) Thread.sleep(10_000) // 취소되지 않으면 10초
            else while (!flag.cancelled) Thread.sleep(sliceMs)
        } catch (_: InterruptedException) {
        }
        endedAt.set(System.nanoTime())
    })
    handle.start()
    ready.await()
    // 조각 sleep 의 어느 위치에서 취소가 들어오는지 고르게 퍼지도록 임의 지연
    Thread.sleep(30 + (Math.random() * maxOf(sliceMs, 1)).toLong())
    val t0 = System.nanoTime()
    if (useInterrupt) handle.interrupt() else flag.cancelled = true
    handle.join()
    return toMs(endedAt.get() - t0)
}

// ---------- 1-4. 취소 반응 속도: CPU 를 계속 쓰는 중(바쁜 루프) ----------

private enum class Busy { NO_CHECK, CHECK_INTERRUPT, CHECK_FLAG }

fun experimentThreadCancelBusy() {
    report("[1-4] 취소 반응(바쁜 루프): 500ms 안에 멈췄는지 / 멈췄다면 몇 ms 걸렸는지")
    report("      확인하는 루프는 20회, 확인 안 하는 루프는 3회(1회당 500ms 소요) 반복한다. 확인하는 쪽은 중앙값/최대(ms).")
    busyReport("Thread   interrupt() / 루프가 확인 안 함  ", LibraryThreadRunner, Busy.NO_CHECK, interrupt = true, trials = 3)
    busyReport("Thread   interrupt() / isInterrupted 확인", LibraryThreadRunner, Busy.CHECK_INTERRUPT, interrupt = true, trials = 20)
    busyReport("Thread   플래그      / 플래그 확인        ", LibraryThreadRunner, Busy.CHECK_FLAG, interrupt = false, trials = 20)
    report("  MyThread interrupt() 없음 (해당 없음)")
    busyReport("MyThread 플래그      / 플래그 확인        ", MyThreadRunner, Busy.CHECK_FLAG, interrupt = false, trials = 20)
}

private fun busyReport(label: String, runner: Runner, mode: Busy, interrupt: Boolean, trials: Int) {
    val results = List(trials) { busyTrial(runner, mode, interrupt) } // 멈춘 시간(ms), 못 멈췄으면 null
    val stopped = results.filterNotNull()
    val text = if (stopped.isEmpty()) {
        "${trials}회 모두 500ms 안에 멈추지 않음"
    } else {
        "멈춤 ${stopped.size}/${trials}회  중앙값=${fmt(median(stopped))}  최대=${fmt(stopped.max())}"
    }
    report("  $label → $text")
}

private fun busyTrial(runner: Runner, mode: Busy, interrupt: Boolean): Double? {
    val safety = AtomicBoolean(false) // 시험이 끝나면 스레드를 풀어 주기 위한 안전장치
    val flag = CancelFlag()
    val ready = CountDownLatch(1)
    val endedAt = AtomicLong(0)
    val handle = runner.create(Runnable {
        ready.countDown()
        var x = 0L
        when (mode) {
            Busy.NO_CHECK -> while (!safety.get()) x++
            Busy.CHECK_INTERRUPT -> while (!Thread.currentThread().isInterrupted && !safety.get()) x++
            Busy.CHECK_FLAG -> while (!flag.cancelled && !safety.get()) x++
        }
        sink = x
        endedAt.set(System.nanoTime())
    })
    handle.start()
    ready.await()
    Thread.sleep(50)
    val t0 = System.nanoTime()
    if (interrupt) handle.interrupt() else flag.cancelled = true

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

// ---------- 1-5. 작업이 예외를 던지면 join 은 어떻게 되는가 ----------

fun experimentThreadException() {
    report("[1-5] 예외: 작업이 예외를 던졌을 때 join() 이 1.5초 안에 돌아오는가")
    val previous = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { _, _ -> } // 스택 트레이스 출력 억제
    try {
        for (runner in runners) {
            val handle = runner.create(Runnable { throw IllegalStateException("boom") })
            handle.start()
            val joined = CountDownLatch(1)
            val joiner = Thread {
                handle.join()
                joined.countDown()
            }
            joiner.isDaemon = true // join 이 영원히 막혀도 JVM 종료를 막지 않도록
            joiner.start()
            val returned = joined.await(1500, TimeUnit.MILLISECONDS)
            report("  ${runner.name} join() 반환 = $returned")
        }
    } finally {
        Thread.setDefaultUncaughtExceptionHandler(previous)
    }
}
