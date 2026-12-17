package thread_coroutine.test_coroutine_senario.experiment

import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.yield
import thread_coroutine.MyCoroutine
import thread_coroutine.MyTimer
import thread_coroutine.continuation.MyCancellableContinuation
import thread_coroutine.dispatcher.MyDispatcher
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext

// ---------- 라이브러리 코루틴(kotlinx.coroutines)과 MyCoroutine 에 똑같은 시나리오를 적용하기 위한 어댑터 ----------
// 공정한 비교를 위해 둘 다 "워커 스레드 1개짜리 디스패처"에서 돌린다. (MyDispatcher 가 워커 1개이기 때문)

enum class Kind {
    EMPTY,        // 중단점 2번, 매번 즉시 재개(디스패처를 한 번씩 거침)
    SLEEP,        // 중단점 2번, 각각 sleepMs/2 만큼 delay
    BUSY_CHECK,   // 바쁜 루프 + 취소 여부를 확인
    BUSY_NOCHECK, // 바쁜 루프 + 취소 여부를 확인하지 않음
    THROW         // 예외를 던짐
}

// safety: 바쁜 루프를 시험이 끝난 뒤 풀어 주기 위한 안전장치
class Plan(val kind: Kind, val sleepMs: Long = 0, val safety: AtomicBoolean = AtomicBoolean(false))

// 작업이 끝날 때마다 done() 이 불린다. 개수와 마지막 완료 시각, 실패 여부를 기록한다.
class Tracker(n: Int) {
    val latch = CountDownLatch(n)
    val completed = AtomicInteger()
    val failed = AtomicInteger()

    @Volatile
    var lastDoneAt = 0L

    @Volatile
    var lastFailure: Throwable? = null

    fun done(failure: Throwable?) {
        if (failure != null) {
            failed.incrementAndGet()
            lastFailure = failure
        }
        lastDoneAt = System.nanoTime()
        completed.incrementAndGet()
        latch.countDown()
    }
}

interface CoTask {
    fun start()
    fun cancel()
}

interface CoRunner {
    val name: String
    fun create(plan: Plan, tracker: Tracker): CoTask
    fun close()
}

private val EMPTY_PLAN = Plan(Kind.EMPTY)

// 워커/타이머 스레드를 미리 만들어 두어, 측정 구간에 스레드 생성 비용이 섞이지 않게 한다.
private fun CoRunner.warmUp() {
    val tracker = Tracker(1)
    create(EMPTY_PLAN, tracker).start()
    tracker.latch.await()
}

class LibraryCoroutineRunner : CoRunner {
    override val name = "kotlinx   "
    private val executor = Executors.newSingleThreadExecutor { r -> Thread(r, "lib-worker").apply { isDaemon = true } }
    private val dispatcher: ExecutorCoroutineDispatcher = executor.asCoroutineDispatcher()
    private val scope = CoroutineScope(dispatcher + SupervisorJob() + CoroutineExceptionHandler { _, _ -> })

    init {
        warmUp()
    }

    override fun create(plan: Plan, tracker: Tracker): CoTask {
        val job = scope.launch(start = CoroutineStart.LAZY) {
            when (plan.kind) {
                Kind.EMPTY -> {
                    yield()
                    yield()
                }

                Kind.SLEEP -> {
                    delay(plan.sleepMs / 2)
                    delay(plan.sleepMs / 2)
                }

                Kind.BUSY_CHECK -> {
                    var x = 0L
                    while (isActive && !plan.safety.get()) x++
                    sink = x
                }

                Kind.BUSY_NOCHECK -> {
                    var x = 0L
                    while (!plan.safety.get()) x++
                    sink = x
                }

                Kind.THROW -> throw IllegalStateException("boom")
            }
        }
        job.invokeOnCompletion { cause -> tracker.done(cause) }
        return object : CoTask {
            override fun start() {
                job.start()
            }

            override fun cancel() = job.cancel()
        }
    }

    override fun close() {
        dispatcher.close()
    }
}

class MyCoroutineRunner : CoRunner {
    override val name = "MyCoroutine"
    private val dispatcher = MyDispatcher()

    init {
        warmUp()
    }

    override fun create(plan: Plan, tracker: Tracker): CoTask {
        val completion = object : Continuation<Int?> {
            override val context = EmptyCoroutineContext
            override fun resumeWith(result: Result<Int?>) = tracker.done(result.exceptionOrNull())
        }
        // MyCoroutine 은 본문에서 자기 취소 여부를 확인할 공개 API 가 없어서(ISSUES.md B19) 시험용 causeProbe() 로 우회한다.
        val ref = arrayOfNulls<MyCoroutine>(1)
        val awaitValue: (MyCancellableContinuation) -> Unit = when (plan.kind) {
            Kind.EMPTY -> { c -> c.resumeWith(Result.success(1)) }
            Kind.SLEEP -> { c -> MyTimer.schedule(plan.sleepMs / 2, c, 1) }
            Kind.BUSY_CHECK -> { _ ->
                var x = 0L
                while (ref[0]!!.causeProbe() == null && !plan.safety.get()) x++
                sink = x
            }

            Kind.BUSY_NOCHECK -> { _ ->
                var x = 0L
                while (!plan.safety.get()) x++
                sink = x
            }

            Kind.THROW -> { _ -> throw IllegalStateException("boom") }
        }
        val coroutine = MyCoroutine(dispatcher, completion, awaitValue)
        ref[0] = coroutine
        return object : CoTask {
            override fun start() = coroutine.start()
            override fun cancel() = coroutine.cancel()
        }
    }

    override fun close() {
        dispatcher.close()
    }
}

fun coroutineRunners(): List<CoRunner> = listOf(LibraryCoroutineRunner(), MyCoroutineRunner())
