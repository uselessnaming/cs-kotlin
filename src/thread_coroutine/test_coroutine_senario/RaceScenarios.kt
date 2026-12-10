package thread_coroutine.test_coroutine_senario

import thread_coroutine.*
import thread_coroutine.MyJob.AttachResult
import thread_coroutine.dispatcher.MyDispatchers
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.Continuation
import kotlin.coroutines.cancellation.CancellationException

// R1: 부모 run 중 자식 1개, 바깥 cancel()이 랜덤 타이밍으로 경합
fun r1() = Stats("R1 launch/attach vs 바깥 cancel ").also { st ->
    repeat(N) {
        val s = MyScope(); val comp = CountingCompletion(); val child = MyCoroutine(disp, comp, fast())
        var runRet = 0L; var r: Result<Int?>? = null; var ex = false
        val t = th { r = s.run { sc -> ex = true; if (sc.attachChild(child) == AttachResult.ATTACHED) child.start(); 5 }; runRet = System.nanoTime() }
        val c = th { spin(rnd(600_000)); s.cancel() }
        t.join(5000); c.join(5000)
        if (t.isAlive) { st.hang++; return@repeat }
        if (!ex) { st.b++; st.notRun++; if (!isCancel(r)) st.v("블록 미실행인데 run=$r"); return@repeat }
        if (!waitChild(comp)) { st.v("자식 미종료"); return@repeat }
        if (comp.count.get() != 1) st.v("자식 completion=${comp.count.get()}")
        val rr = r!!
        if (rr.isSuccess) { st.a++; if (!ok310(comp.res)) st.v("run 성공인데 자식=${comp.res}") } else { st.b++; if (!isCancel(rr)) st.v("run 실패가 취소가 아님 $rr") }
        if (comp.at > runRet) st.v("자식이 run 반환보다 늦게 끝남")
        if (stateOf(s) != MyJob.State.COMPLETED && stateOf(s) != MyJob.State.CANCELLED) st.v("스코프 비종료 ${stateOf(s)}")
        if (childCountOf(s) != 0) st.v("자식 목록 남음")
    }
}

// R2: 블록 종료(COMPLETING 진입)와 다른 스레드의 attach가 겹침
fun r2() = Stats("R2 블록 종료 vs 다른 스레드 attach ").also { st ->
    repeat(N) {
        val s = MyScope(); val comp = CountingCompletion(); val child = MyCoroutine(disp, comp, fast())
        var runRet = 0L; var r: Result<Int?>? = null; var ar: AttachResult? = null
        val t = th { r = s.run { spin(rnd(300_000)); 1 }; runRet = System.nanoTime() }
        val b = th { spin(rnd(300_000)); ar = s.attachChild(child); if (ar == AttachResult.ATTACHED) child.start() }
        t.join(5000); b.join(5000)
        if (t.isAlive || b.isAlive) { st.hang++; return@repeat }
        if (!waitChild(comp)) { st.v("자식 미종료 ar=$ar"); return@repeat }
        if (comp.count.get() != 1) st.v("자식 completion=${comp.count.get()}")
        if (r != Result.success(1)) st.v("run=$r")
        if (ar == AttachResult.ATTACHED) { st.a++; if (!ok310(comp.res)) st.v("받아들여진 자식 결과=${comp.res}"); if (comp.at > runRet) st.v("부모가 받아들인 자식보다 먼저 끝남") }
        else { st.b++; if (!isCancel(comp.res)) st.v("거절된 자식 결과=${comp.res}") }
    }
}

// R3: 자식 1개 실패 + 형제 2개 + 바깥 cancel 경합
fun r3() = Stats("R3 자식 실패 전파 vs 바깥 cancel   ").also { st ->
    repeat(N) {
        val s = MyScope(); val cs = List(3) { CountingCompletion() }
        val kids = listOf(MyCoroutine(disp, cs[0], { throw RuntimeException("kidBoom") }), MyCoroutine(disp, cs[1], slow(1_000_000)), MyCoroutine(disp, cs[2], slow(1_000_000)))
        var r: Result<Int?>? = null; var runRet = 0L; var ex = false
        val t = th { r = s.run { sc -> ex = true; kids.forEach { k -> if (sc.attachChild(k) == AttachResult.ATTACHED) k.start() }; 3 }; runRet = System.nanoTime() }
        val c = th { spin(rnd(1_200_000)); s.cancel() }
        t.join(5000); c.join(5000)
        if (t.isAlive) { st.hang++; return@repeat }
        if (!ex) { st.notRun++; if (!isCancel(r)) st.v("블록 미실행인데 run=$r"); return@repeat }
        cs.forEachIndexed { i, k -> if (!waitChild(k)) st.v("자식$i 미종료") else if (k.count.get() != 1) st.v("자식$i completion=${k.count.get()}") }
        if (!isCancel(r)) st.v("run=$r") else st.a++
        if (cs[0].res?.exceptionOrNull().let { it !is RuntimeException && it !is CancellationException }) st.v("실패한 자식 결과=${cs[0].res}")
        if (cs.any { it.at > runRet }) st.v("자식이 run 반환보다 늦게 끝남")
        if (stateOf(s) != MyJob.State.CANCELLED) st.v("스코프 상태 ${stateOf(s)}")
    }
}

// R4: 여러 스레드가 동시에 cancel(), 자식 2개 진행 중
fun r4() = Stats("R4 cancel() 3스레드 동시 호출          ").also { st ->
    repeat(N) {
        val s = MyScope(); val cs = List(2) { CountingCompletion() }
        val kids = cs.map { MyCoroutine(disp, it, slow(800_000)) }
        var r: Result<Int?>? = null; var ex = false
        val t = th { r = s.run { sc -> ex = true; kids.forEach { k -> if (sc.attachChild(k) == AttachResult.ATTACHED) k.start() }; 7 } }
        val cancellers = List(3) { th { spin(rnd(500_000)); s.cancel() } }
        t.join(5000); cancellers.forEach { it.join(5000) }
        if (t.isAlive) { st.hang++; return@repeat }
        if (!ex) { st.notRun++; if (!isCancel(r)) st.v("블록 미실행인데 run=$r"); return@repeat }
        cs.forEachIndexed { i, k -> if (!waitChild(k)) st.v("자식$i 미종료") else if (k.count.get() != 1) st.v("자식$i completion=${k.count.get()}") }
        val rr = r!!
        if (rr.isSuccess) st.a++ else { st.b++; if (!isCancel(rr)) st.v("run=$rr") }
        if (stateOf(s) != MyJob.State.COMPLETED && stateOf(s) != MyJob.State.CANCELLED) st.v("상태 ${stateOf(s)}")
    }
}

// R5: run 시작(NEW→ACTIVE)과 cancel() 경합 (자식 없음)
fun r5() = Stats("R5 run 시작 vs cancel (NEW 경합)       ").also { st ->
    repeat(N) {
        val s = MyScope(); var executed = false; var r: Result<Int?>? = null
        val t = th { r = s.run { executed = true; 1 } }
        val c = th { spin(rnd(50_000)); s.cancel() }
        t.join(5000); c.join(5000)
        if (t.isAlive) { st.hang++; return@repeat }
        val rr = r!!
        if (rr.isSuccess) st.a++ else { st.b++; if (!isCancel(rr)) st.v("run=$rr") }
        if (!executed && rr.isSuccess) st.v("블록 미실행인데 성공")
        if (stateOf(s) != MyJob.State.COMPLETED && stateOf(s) != MyJob.State.CANCELLED) st.v("상태 ${stateOf(s)}")
    }
}

fun mainRace() {
    r1().print("run 성공", "run 취소")
    r2().print("받아들여짐", "거절됨")
    r3().print("run 취소")
    r4().print("run 성공", "run 취소")
    r5().print("run 성공", "run 취소")
    println("끝")
}
