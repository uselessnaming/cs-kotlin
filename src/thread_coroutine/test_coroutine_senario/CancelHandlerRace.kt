package thread_coroutine.test_coroutine_senario

import thread_coroutine.*
import thread_coroutine.job.MyDeferred
import thread_coroutine.dispatcher.MyDispatchers
import thread_coroutine.continuation.MyCancellableContinuation
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException

private fun handlerField(j: MyJob) = MyJob::class.java.getDeclaredField("handler").apply { isAccessible = true }.get(j)

fun mainCancelHandlerRace() {
    // H2: 등록 vs 취소 경합. 핸들러는 정확히 한 번(등록이 먼저면 취소 쪽에서, 취소가 먼저면 등록 쪽에서) 실행되어야 한다.
    var zero = 0; var one = 0; var many = 0; var hang = 0
    repeat(20000) {
        val j = MyJob(); j.tryStart()
        val ran = AtomicInteger()
        val a = th {
            val r = j.registerCancelHandler { ran.incrementAndGet() }
            if (r is MyJob.RegisterHandlerResult.AlreadyCancelled) ran.incrementAndGet()
        }
        val b = th {
            val r = j.tryCancel(CancellationException("c"))
            if (r is MyJob.CancelResult.Requested) r.handler?.invoke(CancellationException("c"))
        }
        a.join(3000); b.join(3000)
        if (a.isAlive || b.isAlive) { hang++; return@repeat }
        when (ran.get()) { 0 -> zero++; 1 -> one++; else -> many++ }
    }
    println("H2 등록 vs 취소 20000회: 0번 실행=$zero  정확히 1번=$one  2번 이상=$many  hang=$hang")

    // H3: 취소 → 확정 뒤에도 핸들러 참조가 남아 있는지
    val j = MyJob(); j.tryStart()
    j.registerCancelHandler { }
    j.tryCancel(CancellationException("c"))
    j.complete(Result.failure(CancellationException("c")))
    println("H3 취소 요청 → 확정(CANCELLED) 뒤 핸들러 필드 = " + (handlerField(j)?.let { "남아 있음" } ?: "null"))

    // H4: 핸들러가 없는 코루틴을 취소하면 어떻게 되는가 (기존 모든 코루틴이 이 경우)
    val k = MyCoroutine(disp, CountingCompletion(), slow(2_000_000_000))
    k.start(); Thread.sleep(50)
    val ex = runCatching { k.cancel() }.exceptionOrNull()
    Thread.sleep(300)
    println("H4 핸들러 없는 코루틴 cancel(): 던진 예외=" + (ex?.let { "${it.javaClass.simpleName}" } ?: "없음") + "  코루틴 상태=" + stateOf(k) + "  (정상이면 CANCELLED)")
}
