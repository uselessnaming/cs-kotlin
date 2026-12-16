package thread_coroutine.test_coroutine_senario

import thread_coroutine.*
import thread_coroutine.continuation.MyCancellableContinuation
import java.util.concurrent.atomic.AtomicInteger

// T1: 중단 지점마다 핸들러를 등록하는 awaitValue. 두 번째 등록이 예외 없이 되고, 취소는 현재(두 번째) 핸들러만 실행해야 한다.
fun mainHandlerPerSuspension() {
    run {
        val oc = CountingCompletion(); val h1 = AtomicInteger(); val h2 = AtomicInteger(); val calls = AtomicInteger()
        val k = MyCoroutine(disp, oc, { c: MyCancellableContinuation ->
            val n = calls.incrementAndGet()
            c.invokeOnCancellation { if (n == 1) h1.incrementAndGet() else h2.incrementAndGet() }
            Thread { Thread.sleep(30); c.resumeWith(Result.success(100)) }.apply { isDaemon = true }.start()
        })
        k.start(); waitChild(oc, 3000)
        println("T1 정상 진행(등록 2번): 결과=" + oc.res + " 완료콜백=" + oc.count.get() + "회 (기대 Success(210)..? 구간식 a+y+value)")
    }
    run {
        val oc = CountingCompletion(); val h1 = AtomicInteger(); val h2 = AtomicInteger(); val calls = AtomicInteger()
        val k = MyCoroutine(disp, oc, { c: MyCancellableContinuation ->
            val n = calls.incrementAndGet()
            c.invokeOnCancellation { if (n == 1) h1.incrementAndGet() else h2.incrementAndGet() }
            if (n == 1) Thread { Thread.sleep(30); c.resumeWith(Result.success(100)) }.apply { isDaemon = true }.start()
            // n == 2: 재개하지 않고 멈춰 있다
        })
        k.start(); Thread.sleep(300); k.cancel(); waitChild(oc, 3000); Thread.sleep(100)
        println("T2 두 번째 중단 중 취소: 결과=" + oc.res + " 완료콜백=" + oc.count.get() + "회  첫 핸들러 실행=" + h1.get() + "회(기대 0)  두번째 핸들러 실행=" + h2.get() + "회(기대 1)")
    }
    run { // 취소된 뒤에 등록하는 경우: 즉시 실행
        val oc = CountingCompletion(); val h = AtomicInteger(); val calls = AtomicInteger()
        val gate = java.util.concurrent.CountDownLatch(1)
        val k = MyCoroutine(disp, oc, { c: MyCancellableContinuation ->
            calls.incrementAndGet(); gate.await()
            c.invokeOnCancellation { h.incrementAndGet() }
        })
        k.start(); Thread.sleep(100); k.cancel(); gate.countDown(); waitChild(oc, 3000); Thread.sleep(100)
        println("T3 취소 직후에 등록: 결과=" + oc.res + " 핸들러 실행=" + h.get() + "회(기대 1, 등록하면서 즉시)")
    }
}
