package thread_coroutine.test_coroutine_senario

import thread_coroutine.*
import thread_coroutine.MyJob.AttachResult
import thread_coroutine.dispatcher.MyDispatchers

import java.util.concurrent.ThreadLocalRandom
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.Continuation
import kotlin.coroutines.cancellation.CancellationException

class CountingCompletion : Continuation<Int?> {
    override val context = kotlin.coroutines.EmptyCoroutineContext
    val count = AtomicInteger()
    @Volatile var at = 0L
    @Volatile var res: Result<Int?>? = null
    override fun resumeWith(result: Result<Int?>) { res = result; at = System.nanoTime(); count.incrementAndGet() }
}

fun spin(ns: Int) { val t = System.nanoTime(); while (System.nanoTime() - t < ns) {} }
fun rnd(n: Int) = ThreadLocalRandom.current().nextInt(n)
fun fast(): (Continuation<Int?>) -> Unit { val n = AtomicInteger(); return { c -> c.resumeWith(Result.success(if (n.getAndIncrement() == 0) 100 else 200)) } }
fun slow(maxNs: Int): (Continuation<Int?>) -> Unit {
    val n = AtomicInteger()
    return { c ->
        val v = if (n.getAndIncrement() == 0) 100 else 200
        Thread { spin(rnd(maxNs)); c.resumeWith(Result.success(v)) }.apply { isDaemon = true }.start()
    }
}
fun th(f: () -> Unit): Thread = Thread { f() }.apply { isDaemon = true; start() }
fun isCancel(r: Result<Int?>?) = r != null && r.isFailure && r.exceptionOrNull() is CancellationException
fun ok310(r: Result<Int?>?) = r != null && r.isSuccess && r.getOrNull() == 310

class Stats(val name: String) {
    var hang = 0; var viol = 0; val notes = mutableListOf<String>()
    var a = 0; var b = 0; var notRun = 0
    fun v(msg: String) { viol++; if (notes.size < 4) notes += msg }
    fun print(la: String = "", lb: String = "") = println("$name  hang=$hang  위반=$viol  블록미실행=$notRun" + (if (la.isNotEmpty()) "  $la=$a" else "") + (if (lb.isNotEmpty()) "  $lb=$b" else "") + (if (notes.isNotEmpty()) "\n    예: " + notes.joinToString(" | ") else ""))
}

fun waitChild(c: CountingCompletion, ms: Long = 1500): Boolean { val end = System.currentTimeMillis() + ms; while (c.count.get() == 0 && System.currentTimeMillis() < end) Thread.sleep(0, 200_000); return c.count.get() > 0 }

val N = 5000
val disp = MyDispatchers.DefaultDispatcher

