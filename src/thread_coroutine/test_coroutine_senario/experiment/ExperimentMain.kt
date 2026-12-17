package thread_coroutine.test_coroutine_senario.experiment

// 실행: 인자 없이 실행하면 all 에 있는 전부, 인자로 아래 이름을 하나 이상 줄 수 있다.
// 작업 개수를 줄이려면 VM 옵션에 -Dexp.scale=0.1 을 준다.
// 새 실험은 all 목록과 when 분기에 같이 추가한다.
fun main(args: Array<String>) {
//    val all = listOf("thread", "coroutine", "versus", "my", "final")
    val all = listOf("final")
    for (name in if (args.isEmpty()) all else args.toList()) {
        report("=== $name")
        silently {
            when (name) {
                "thread" -> {
                    experimentThreadCreate()
                    experimentThreadSleepers()
                    experimentThreadCancelSleeping()
                    experimentThreadCancelBusy()
                    experimentThreadException()
                }
                "coroutine" -> {
                    experimentCoroutineCreate()
                    experimentCoroutineSleepers()
                    experimentCoroutineCancelSleeping()
                    experimentCoroutineCancelBusy()
                    experimentCoroutineException()
                    experimentCoroutineScopeCancel()
                }
                "coroutine-create" -> experimentCoroutineCreate()
                "coroutine-sleepers" -> experimentCoroutineSleepers()
                "coroutine-cancel-sleeping" -> experimentCoroutineCancelSleeping()
                "coroutine-cancel-busy" -> experimentCoroutineCancelBusy()
                "coroutine-exception" -> experimentCoroutineException()
                "coroutine-scope-cancel" -> experimentCoroutineScopeCancel()
                "versus" -> {
                    experimentVersusWaiting()
                    experimentVersusCreate()
                    experimentVersusCancelSleeping()
                    experimentVersusCancelBusy()
                    experimentVersusTimerAccuracy()
                    experimentVersusPingPong()
                }
                "versus-waiting" -> experimentVersusWaiting()
                "versus-create" -> experimentVersusCreate()
                "versus-cancel-sleeping" -> experimentVersusCancelSleeping()
                "versus-cancel-busy" -> experimentVersusCancelBusy()
                "versus-timer" -> experimentVersusTimerAccuracy()
                "versus-pingpong" -> experimentVersusPingPong()
                "my" -> {
                    experimentMyWaiting()
                    experimentMyCreate()
                    experimentMyCancelSleeping()
                    experimentMyCancelBusy()
                    experimentMyTimerAccuracy()
                    experimentMySwitch()
                }
                "my-waiting" -> experimentMyWaiting()
                "my-create" -> experimentMyCreate()
                "my-cancel-sleeping" -> experimentMyCancelSleeping()
                "my-cancel-busy" -> experimentMyCancelBusy()
                "my-timer" -> experimentMyTimerAccuracy()
                "my-switch" -> experimentMySwitch()
                "final" -> {
                    experimentFinalCancelSleeping()
                    experimentFinalTimer()
                    experimentFinalScale()
                    experimentFinalBlocking()
                    experimentFinalSiblings()
                    experimentFinalCpu()
                }
                "final-cancel" -> experimentFinalCancelSleeping()
                "final-timer" -> experimentFinalTimer()
                "final-scale" -> experimentFinalScale()
                "final-blocking" -> experimentFinalBlocking()
                "final-siblings" -> experimentFinalSiblings()
                "final-cpu" -> experimentFinalCpu()
                "thread-create" -> experimentThreadCreate()
                "thread-sleepers" -> experimentThreadSleepers()
                "thread-cancel-sleeping" -> experimentThreadCancelSleeping()
                "thread-cancel-busy" -> experimentThreadCancelBusy()
                "thread-exception" -> experimentThreadException()
                else -> report("알 수 없는 실험: $name")
            }
        }
    }
}
