package thread_coroutine.test_coroutine_senario

import thread_coroutine.*
import thread_coroutine.MyJob.AttachResult
import thread_coroutine.dispatcher.MyDispatchers

// 실행: 인자 없이 실행하면 전부, 인자로 race / nest / nest2 / nest3 / sp / sp2 중 하나를 줄 수 있다.
fun main(args: Array<String>) {
    val all = listOf("sp", "sp2", "nest", "nest2", "nest3", "race")
    for (name in if (args.isEmpty()) all else args.toList()) {
        println("=== $name")
        when (name) {
            "race" -> mainRace()
            "nest" -> mainNest()
            "nest2" -> mainNest2()
            "nest3" -> mainNest3()
            "sp" -> mainSP()
            "sp2" -> mainSP2()
            else -> println("알 수 없는 시나리오: $name")
        }
    }
}
