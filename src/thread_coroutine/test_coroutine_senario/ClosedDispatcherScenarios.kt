package thread_coroutine.test_coroutine_senario

import thread_coroutine.*
import thread_coroutine.dispatcher.MyDispatcher

fun mainClosedDispatcher() {
    // D0: 닫힌 뒤 dispatch를 직접 부르면
    run {
        val d = MyDispatcher(); d.close()
        val ex = runCatching { d.dispatch { } }.exceptionOrNull()
        println("D0 닫힌 디스패처에 dispatch: " + (ex?.let { "${it.javaClass.simpleName}: ${it.message}" } ?: "예외 없음"))
    }
    // D1: 코루틴이 delay 중일 때 디스패처를 닫으면 → 타이머가 재개를 시도하는 순간
    run {
        val d = MyDispatcher(); val oc = CountingCompletion()
        val k = MyCoroutine(d, oc, { c -> MyTimer.schedule(200, c, 5) })
        k.start(); Thread.sleep(50); d.close()
        waitChild(oc, 1500)
        println("D1 delay 중 디스패처 close: 완료콜백=${oc.count.get()}회 결과=${oc.res} 코루틴 상태=${stateOf(k)}  (정상이면 종료되어 완료콜백 1회)")
    }
    // D2: 디스패처를 닫은 뒤 cancel()
    run {
        val d = MyDispatcher(); val oc = CountingCompletion()
        val k = MyCoroutine(d, oc, slow(2_000_000_000))
        k.start(); Thread.sleep(50); d.close()
        val ex = runCatching { k.cancel() }.exceptionOrNull()
        waitChild(oc, 1500)
        println("D2 close 뒤 cancel(): cancel()이 던진 예외=" + (ex?.let { "${it.javaClass.simpleName}: ${it.message}" } ?: "없음") + "  완료콜백=${oc.count.get()}회 결과=${oc.res} 상태=${stateOf(k)}  (정상이면 취소로 종료)")
    }
    // D3: 닫힌 디스패처에서 start()
    run {
        val d = MyDispatcher(); d.close(); val oc = CountingCompletion()
        val k = MyCoroutine(d, oc, slow(1_000_000))
        val ex = runCatching { k.start() }.exceptionOrNull()
        println("D3 닫힌 디스패처에서 start(): 예외=" + (ex?.let { "${it.javaClass.simpleName}: ${it.message}" } ?: "없음") + "  상태=${stateOf(k)}")
    }
}

fun mainClosedDispatcher2() {
    // D4: 부모 스코프 안에서 닫힌 디스패처로 launch → 스코프가 끝나는가
    val d = MyDispatcher(); d.close()
    val s = MyScope()
    var r: Result<Int?>? = null
    var thrown: Throwable? = null
    val t = th { try { r = s.run { sc -> sc.launch(d, awaitValue = fast()); 7 } } catch (e: Throwable) { thrown = e } }
    t.join(2500)
    println("D4 스코프 안에서 닫힌 디스패처로 launch: 스레드 종료=${!t.isAlive}  run 결과=$r  던진 예외=${thrown?.javaClass?.simpleName}: ${thrown?.message}  스코프 상태=${stateOf(s)}")
}

fun mainClosedDispatcher3() {
    // D5: 닫힌 디스패처로 async → awaitBlocking이 무엇을 던지는가, 형제/부모는 영향받는가
    val d = MyDispatcher(); d.close()
    val s = MyScope()
    var thrown: Throwable? = null
    var sibling: Result<Int?>? = null
    var r: Result<Int?>? = null
    val t = th {
        r = s.run { sc ->
            val bad = sc.async(d, awaitValue = fast())
            val ok = sc.async(awaitValue = fast())
            thrown = runCatching { bad.awaitBlocking() }.exceptionOrNull()
            sibling = runCatching { ok.awaitBlocking() }
            7
        }
    }
    t.join(3000)
    println("D5 async 거절: 스레드 종료=${!t.isAlive} awaitBlocking 던짐=${thrown?.javaClass?.simpleName}: ${thrown?.message} cause=${thrown?.cause?.javaClass?.simpleName} 형제=$sibling run=$r")
}
