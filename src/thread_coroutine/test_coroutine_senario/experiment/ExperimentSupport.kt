package thread_coroutine.test_coroutine_senario.experiment

import java.io.OutputStream
import java.io.PrintStream
import java.lang.management.ManagementFactory

// 측정 중에는 System.out 을 버리므로, 결과는 반드시 report() 로 출력한다.
private val realOut: PrintStream = System.out
private val threadBean = ManagementFactory.getThreadMXBean()

// 작업 개수를 줄이고 싶을 때: 실행 옵션에 -Dexp.scale=0.1 (기본 1.0)
fun scaled(n: Int): Int {
    val scale = System.getProperty("exp.scale")?.toDoubleOrNull() ?: 1.0
    return maxOf(1, (n * scale).toInt())
}

fun report(line: String = "") = realOut.println(line)

// MyThread / MyCoroutine 이 상태 변화를 println 하므로, 측정 구간 동안은 표준 출력을 버린다.
fun <T> silently(block: () -> T): T {
    val previous = System.out
    System.setOut(PrintStream(OutputStream.nullOutputStream()))
    try {
        return block()
    } finally {
        System.setOut(previous)
    }
}

fun liveThreads(): Int = threadBean.threadCount

// 실행 구간 안에서 동시에 살아 있던 JVM 스레드 수의 최댓값을 재기 위한 쌍
fun resetPeakThreads() = threadBean.resetPeakThreadCount()

fun peakThreads(): Int = threadBean.peakThreadCount

fun usedHeapMb(): Long {
    System.gc()
    val runtime = Runtime.getRuntime()
    return (runtime.totalMemory() - runtime.freeMemory()) / 1024 / 1024
}

fun toMs(nanos: Long): Double = nanos / 1_000_000.0

fun median(values: List<Double>): Double = values.sorted()[values.size / 2]

fun fmt(value: Double): String = String.format("%.2f", value)

// JIT 가 반복문 전체를 지워 버리지 못하게 결과를 어딘가에 남긴다.
@Volatile
var sink: Long = 0
