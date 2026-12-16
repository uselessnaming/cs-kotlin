package thread_coroutine.test_coroutine_senario

import thread_coroutine.*
import thread_coroutine.job.MyDeferred
import thread_coroutine.continuation.MyCancellableContinuation
import thread_coroutine.dispatcher.MyDispatchers
import kotlin.coroutines.Continuation
import kotlin.coroutines.cancellation.CancellationException

private fun outcomeOf(f: () -> Int?): String =
    try { "값=" + f() } catch (e: Throwable) { "던짐 ${e.javaClass.simpleName}: ${e.message}" + (e.cause?.let { " (cause=${it.javaClass.simpleName}: ${it.message})" } ?: "") }

fun mainAsync() {
    // A1: 성공. 상태 머신은 10 + 100 + 200 = 310
    run {
        val s = MyScope()
        var d: MyDeferred? = null
        val r = s.run { sc -> d = sc.async(awaitValue = fast()); 1 }
        println("A1 성공: awaitBlocking → " + outcomeOf { d!!.awaitBlocking() } + "  (기대 310)  run=" + r)
    }
    // A2: 본문이 RuntimeException("boom")을 던짐 → awaitBlocking이 같은 예외 객체를 던지는지
    run {
        val boom = RuntimeException("boom")
        val s = MyScope()
        var d: MyDeferred? = null
        val r = s.run { sc -> d = sc.async(awaitValue = { throw boom }); Thread.sleep(300); 1 }
        val thrown = try { d!!.awaitBlocking(); null } catch (e: Throwable) { e }
        println("A2 실패: 던진 예외가 원본 객체와 같음=" + (thrown === boom) + "  종류=" + thrown?.javaClass?.simpleName + "  (같은 호출 두 번째도 같음=" + (runCatching { d!!.awaitBlocking() }.exceptionOrNull() === boom) + ")")
        println("A2 부모 run 결과=" + r.fold({ "Success($it)" }, { "Failure(${it.javaClass.simpleName}, cause=${it.cause?.message})" }) + "  ← async 실패가 부모를 취소하는지")
    }
    // A3: 취소 → CancellationException
    run {
        val s = MyScope()
        var d: MyDeferred? = null
        s.run { sc -> d = sc.async(awaitValue = slow(2_000_000_000)); Thread.sleep(50); d!!.cancel(); 1 }
        println("A3 취소: " + outcomeOf { d!!.awaitBlocking() })
    }
    // A4: 이미 끝난 스코프에서 async (거절 경로)
    run {
        val s = MyScope(); s.run { 1 }
        val d = s.async(awaitValue = { println("   !! awaitValue가 호출됨 (시작되면 안 됨)") })
        println("A4 거절된 async: awaitBlocking → " + outcomeOf { d.awaitBlocking() })
    }
    // A5: 병렬 async 둘, 각각 await → 합
    run {
        val s = MyScope()
        val r = s.run { sc ->
            val a = sc.async(awaitValue = fast()); val b = sc.async(awaitValue = fast())
            a.awaitBlocking()!! + b.awaitBlocking()!!
        }
        println("A5 병렬 둘: run=" + r + "  (기대 620)")
    }
    // A6: await(waiter) 형태 — 이미 끝난 뒤 / 끝나기 전 모두 같은 Result를 받는지
    run {
        val s = MyScope()
        var d: MyDeferred? = null
        s.run { sc -> d = sc.async(awaitValue = slow(50_000_000)); 1 }
        val got = java.util.concurrent.atomic.AtomicReference<Result<Int?>>()
        val latch = java.util.concurrent.CountDownLatch(1)
        d!!.await(object : Continuation<Int?> { override val context = kotlin.coroutines.EmptyCoroutineContext; override fun resumeWith(result: Result<Int?>) { got.set(result); latch.countDown() } })
        latch.await(3, java.util.concurrent.TimeUnit.SECONDS)
        println("A6 await(waiter): " + got.get() + "  이후 awaitBlocking=" + outcomeOf { d!!.awaitBlocking() })
    }
}
