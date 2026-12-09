package thread_coroutine

interface ParentJob {
    fun attachChild(child: ChildJob): MyJob.AttachResult
}