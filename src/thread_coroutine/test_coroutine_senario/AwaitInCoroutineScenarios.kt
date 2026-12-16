package thread_coroutine.test_coroutine_senario

import thread_coroutine.*
import thread_coroutine.job.MyDeferred
import thread_coroutine.continuation.MyCancellableContinuation
import thread_coroutine.MyJob.AttachResult

private fun d2(r: Result<Int?>?) = r?.fold({ "Success($it)" }, { "Failure(${it.javaClass.simpleName}: ${it.message})" }) ?: "미완료"

// 다른 async의 결과를 상태 머신의 중단 지점(awaitValue)에서 await하는 형태
fun mainAwaitInCoroutine() {
    // B1: 안쪽 async가 이미 끝난 뒤에 바깥이 await → 10 + 310 + 310 = 630
    run {
        val s = MyScope(); val oc = CountingCompletion()
        s.run { sc ->
            val inner = sc.async(awaitValue = fast())
            inner.awaitBlocking()
            val outer = MyCoroutine(disp, oc, { c -> inner.await(c) })
            if (sc.attachChild(outer) == AttachResult.ATTACHED) outer.start()
            waitChild(oc); 1
        }
        println("B1 이미 끝난 안쪽 await: 바깥 결과=" + d2(oc.res) + " 완료콜백 횟수=" + oc.count.get() + " (기대 Success(630), 1회)")
    }
    // B2: 안쪽이 아직 끝나기 전에 바깥이 await (느린 안쪽)
    run {
        val s = MyScope(); val oc = CountingCompletion()
        s.run { sc ->
            val inner = sc.async(awaitValue = slow(100_000_000))
            val outer = MyCoroutine(disp, oc, { c -> inner.await(c) })
            if (sc.attachChild(outer) == AttachResult.ATTACHED) outer.start()
            waitChild(oc, 3000); 1
        }
        println("B2 진행 중인 안쪽 await: 바깥 결과=" + d2(oc.res) + " 완료콜백 횟수=" + oc.count.get() + " (기대 Success(630), 1회)")
    }
    // B3: 안쪽이 실패 → 바깥은 같은 예외로 실패해야 함
    run {
        val boom = RuntimeException("boom"); val s = MyScope(); val oc = CountingCompletion()
        val r = s.run { sc ->
            val inner = sc.async(awaitValue = { throw boom })
            val outer = MyCoroutine(disp, oc, { c -> inner.await(c) })
            if (sc.attachChild(outer) == AttachResult.ATTACHED) outer.start()
            waitChild(oc, 3000); 1
        }
        println("B3 안쪽 실패: 바깥 결과=" + d2(oc.res) + " 같은 객체=" + (oc.res?.exceptionOrNull() === boom || oc.res?.exceptionOrNull()?.cause === boom) + " 완료콜백 " + oc.count.get() + "회, 부모 run=" + d2(r))
    }
    // B3b: 부모가 없는 두 코루틴(형제 취소 없음): 안쪽 실패 → 바깥이 같은 예외로 실패해야 함
    run {
        val boom = RuntimeException("boom"); val ic = CountingCompletion(); val oc = CountingCompletion()
        val inner = MyCoroutine(disp, ic, { throw boom })
        val outer = MyCoroutine(disp, oc, { c -> inner.await(c) })
        outer.start(); Thread.sleep(50); inner.start(); waitChild(oc, 3000)
        println("B3b 부모 없는 안쪽 실패: 바깥 결과=" + d2(oc.res) + " 같은 객체=" + (oc.res?.exceptionOrNull() === boom) + " 완료콜백 " + oc.count.get() + "회")
    }
    // B4: 안쪽만 취소(부모는 그대로) → 바깥은 취소로 끝나야 함
    run {
        val s = MyScope(); val oc = CountingCompletion()
        var inner: MyDeferred? = null
        s.run { sc ->
            inner = sc.async(awaitValue = slow(2_000_000_000))
            val outer = MyCoroutine(disp, oc, { c -> inner!!.await(c) })
            if (sc.attachChild(outer) == AttachResult.ATTACHED) outer.start()
            Thread.sleep(100); inner!!.cancel(); waitChild(oc, 3000); 1
        }
        println("B4 안쪽 취소: 바깥 결과=" + d2(oc.res) + " 완료콜백 " + oc.count.get() + "회")
    }
    // B5: 바깥이 await 중에 취소됨 → 나중에 안쪽이 끝나서 늦게 깨워도 바깥은 한 번만 끝나야 함
    run {
        val s = MyScope(); val oc = CountingCompletion()
        s.run { sc ->
            val inner = sc.async(awaitValue = slow(300_000_000))
            val outer = MyCoroutine(disp, oc, { c -> inner.await(c) })
            if (sc.attachChild(outer) == AttachResult.ATTACHED) outer.start()
            Thread.sleep(50); outer.cancel(); Thread.sleep(600); 1
        }
        println("B5 await 중 바깥 취소: 바깥 결과=" + d2(oc.res) + " 완료콜백 " + oc.count.get() + "회 (기대 1회, Failure)")
    }
}
