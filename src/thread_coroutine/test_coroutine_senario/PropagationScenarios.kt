package thread_coroutine.test_coroutine_senario

import thread_coroutine.*
import thread_coroutine.MyJob.AttachResult
import thread_coroutine.dispatcher.MyDispatchers
fun mainNest() {
    val g = MyScope(); val m = MyScope()
    val kc = CountingCompletion(); val k = MyCoroutine(disp, kc, { throw RuntimeException("kidBoom") })
    var mr: Result<Int?>? = null
    val gr = g.run { gs ->
        gs.attachChild(m)
        val tm = th { mr = m.run { ms -> if (ms.attachChild(k) == AttachResult.ATTACHED) k.start(); Thread.sleep(300); 1 } }
        Thread.sleep(600); tm.join(3000)
        println("   (G 블록 끝나기 직전) G.isActive=" + gs.isActive())
        2
    }
    println("M(중간 스코프) = " + d(mr!!))
    println("G(최상위)     = " + d(gr))
}
fun d(r: Result<Int?>) = r.fold({ "Success($it)" }, { "Failure(${it.javaClass.name}: ${it.message})" })

fun late(ms: Long, e: Throwable?): (kotlin.coroutines.Continuation<Int?>) -> Unit = { c -> Thread { Thread.sleep(ms); c.resumeWith(if (e == null) Result.success(100) else Result.failure(e)) }.apply { isDaemon = true }.start() }

fun mainNest2() {
    // S1: M ACTIVE, 손자 K 실패 (Requested 경로) + G의 형제 M2도 같이 취소되는지
    run {
        val g = MyScope(); val m = MyScope(); val m2 = MyScope()
        val k = MyCoroutine(disp, CountingCompletion(), { throw RuntimeException("S1boom") })
        var mr: Result<Int?>? = null; var m2r: Result<Int?>? = null; var m2ex = false
        val gr = g.run { gs ->
            gs.attachChild(m); gs.attachChild(m2)
            val t1 = th { mr = m.run { ms -> if (ms.attachChild(k) == AttachResult.ATTACHED) k.start(); Thread.sleep(400); 1 } }
            val t2 = th { m2r = m2.run { Thread.sleep(2000); 1 } }
            t1.join(5000); t2.join(5000)
            9
        }
        println("S1 M=" + d(mr!!)); println("S1 M2=" + d(m2r!!) + " (2초 대기 중이었음, 취소 전파되면 블록은 끝까지 돌지만 결과는 취소)"); println("S1 G=" + d(gr))
    }
    // S2: M NEW 상태에서 이미 시작된 자식이 실패 (FinishNow 경로)
    run {
        val g = MyScope(); val m = MyScope()
        val k = MyCoroutine(disp, CountingCompletion(), { throw RuntimeException("S2boom") })
        val gr = g.run { gs ->
            gs.attachChild(m)
            if (m.attachChild(k) == AttachResult.ATTACHED) k.start()
            Thread.sleep(500)
            println("S2 (G 블록 끝나기 직전) G.isActive=" + gs.isActive() + "  M 상태=" + stateOf(m))
            9
        }
        println("S2 G=" + d(gr))
    }
    // S3: M COMPLETING 중 자식이 늦게 실패 (ChildrenOnly 경로)
    run {
        val g = MyScope(); val m = MyScope()
        val k = MyCoroutine(disp, CountingCompletion(), late(200, RuntimeException("S3boom")))
        val gr = g.run { gs ->
            gs.attachChild(m)
            val t = th { m.run { ms -> if (ms.attachChild(k) == AttachResult.ATTACHED) k.start(); 1 } }
            Thread.sleep(600); t.join(3000)
            println("S3 (G 블록 끝나기 직전) G.isActive=" + gs.isActive() + "  M 상태=" + stateOf(m))
            9
        }
        println("S3 G=" + d(gr))
    }
}


class ThrowingParent : ParentJob {
    @Volatile var called = 0
    override fun attachChild(child: ChildJob): AttachResult = AttachResult.ATTACHED
    override fun childCancelled(cause: Throwable) { called++; throw RuntimeException("notifyBoom") }
}

// R6a: K를 M의 블록 안에서 attach+start. K 실패 시점과 M 블록 종료 시점이 랜덤 (M이 ACTIVE→Requested / COMPLETING→ChildrenOnly)
fun r6a() = Stats("R6a 손자 실패(M 블록 안에서 시작) → G 취소 ").also { st ->
    repeat(N) {
        val g = MyScope(); val m = MyScope(); val m2 = MyScope()
        val k = MyCoroutine(disp, CountingCompletion(), late2(rnd(400_000)))
        var gr: Result<Int?>? = null; var att: AttachResult? = null
        val t = th {
            gr = g.run { gs ->
                gs.attachChild(m); gs.attachChild(m2)
                val a = th { m.run { ms -> att = ms.attachChild(k); if (att == AttachResult.ATTACHED) k.start(); spin(rnd(400_000)); 1 } }
                val b = th { m2.run { spin(rnd(300_000)); 1 } }
                a.join(5000); b.join(5000)
                if (a.isAlive || b.isAlive) st.hang++
                7
            }
        }
        t.join(5000)
        if (t.isAlive) { st.hang++; return@repeat }
        if (att != AttachResult.ATTACHED) { st.notRun++; return@repeat }
        if (!isCancel(gr)) st.v("G=$gr M=${stateOf(m)}") else st.a++
        if (stateOf(g) != MyJob.State.CANCELLED) st.v("G 상태 ${stateOf(g)}")
    }
}
// R6b: M이 NEW인 동안 K를 attach+start (FinishNow 경로), M.run은 랜덤 지연 뒤 시작
fun r6b() = Stats("R6b 손자 실패(M이 NEW일 때)  → G 취소   ").also { st ->
    repeat(N) {
        val g = MyScope(); val m = MyScope()
        val k = MyCoroutine(disp, CountingCompletion(), late2(rnd(300_000)))
        var gr: Result<Int?>? = null; var mr: Result<Int?>? = null
        val t = th {
            gr = g.run { gs ->
                gs.attachChild(m)
                m.attachChild(k); k.start()
                val a = th { spin(rnd(300_000)); mr = m.run { spin(rnd(100_000)); 1 } }
                a.join(5000)
                if (a.isAlive) st.hang++
                7
            }
        }
        t.join(5000)
        if (t.isAlive) { st.hang++; return@repeat }
        if (!isCancel(gr)) st.v("G=$gr M=${stateOf(m)} mr=$mr") else st.a++
        if (stateOf(g) != MyJob.State.CANCELLED) st.v("G 상태 ${stateOf(g)}")
        if (stateOf(m) != MyJob.State.CANCELLED) st.v("M 상태 ${stateOf(m)}")
    }
}
fun late2(ns: Int): (kotlin.coroutines.Continuation<Int?>) -> Unit = { c -> Thread { spin(ns); c.resumeWith(Result.failure(RuntimeException("r6boom"))) }.apply { isDaemon = true }.start() }

fun mainNest3() {
    // S4: 부모 알림이 예외를 던져도 나머지(자식 취소, 본문 취소, 확정)는 진행되어야 한다
    val m = MyScope(); val tp = ThrowingParent(); m.setParent(tp)
    val k = MyCoroutine(disp, CountingCompletion(), { throw RuntimeException("S4boom") })
    val k2c = CountingCompletion(); val k2 = MyCoroutine(disp, k2c, slow(2_000_000_000))
    val t = th { 
        val r = m.run { ms -> ms.attachChild(k2); k2.start(); if (ms.attachChild(k) == AttachResult.ATTACHED) k.start(); Thread.sleep(500); 1 }
        println("S4 M=" + d(r))
    }
    t.join(6000)
    println("S4 hang=" + t.isAlive + "  알림 호출=" + tp.called + "  형제 k2 결과=" + k2c.res?.let { d(it) } + "  M 상태=" + stateOf(m))
    r6a().print("G 취소"); r6b().print("G 취소")
}
