package com.mihomo.tproxy.data

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** 阻塞式测速请求可能晚于取消返回，只有当前任务能提交进度和结果。 */
internal class SpeedTestSession(private val scope: CoroutineScope) {
    @Volatile private var current: Job? = null
    val active: Boolean get() = current?.isActive == true

    @Synchronized
    fun start(block: suspend (Job) -> Unit) {
        current?.cancel()
        val job = scope.launch(start = CoroutineStart.LAZY) { block(coroutineContext[Job]!!) }
        current = job
        job.start()
    }

    @Synchronized
    fun cancel(reset: () -> Unit) {
        current?.cancel()
        current = null
        reset()
    }

    @Synchronized
    fun publish(owner: Job, update: () -> Unit) {
        if (current === owner && owner.isActive) update()
    }
}
