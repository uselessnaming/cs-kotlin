package thread_coroutine.test_coroutine_senario

// 실행: 인자 없이 실행하면 전부, 인자로 아래 이름 중 하나 이상을 줄 수 있다.
// 새 시나리오는 이 목록(all)과 when 분기에 같이 추가한다.
fun main(args: Array<String>) {
    val all = listOf(
        "sp", "sp2", "nest", "nest2", "nest3", "race",
        "async", "await2", "persusp", "timer",
        "handlerrace", "handlerhook", "handlerboth", "handlerorder",
        "closed", "closed2"
    )
    for (name in if (args.isEmpty()) all else args.toList()) {
        println("=== $name")
        when (name) {
            "race" -> mainRace()
            "nest" -> mainNest()
            "nest2" -> mainNest2()
            "nest3" -> mainNest3()
            "sp" -> mainSP()
            "sp2" -> mainSP2()
            "async" -> mainAsync()
            "await2" -> mainAwaitInCoroutine()
            "persusp" -> mainHandlerPerSuspension()
            "timer" -> mainTimerScenarios()
            "handlerrace" -> mainCancelHandlerRace()
            "handlerhook" -> mainCancelHandlerHook()
            "handlerboth" -> mainCancelHandlerBoth()
            "handlerorder" -> mainCancelHandlerOrder()
            "closed" -> mainClosedDispatcher()
            "closed2" -> { mainClosedDispatcher2(); mainClosedDispatcher3() }
            else -> println("알 수 없는 시나리오: $name")
        }
    }
}
