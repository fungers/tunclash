package com.mihomo.tproxy

import com.mihomo.tproxy.data.SpeedTestSession
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Test

class SpeedTestSessionTest {
    @Test
    fun cancelledRequestsCannotPublishIntoNextTest() = runBlocking {
        val tests = SpeedTestSession(this)
        val started = CompletableDeferred<Unit>()
        val releaseOld = CompletableDeferred<Unit>()
        val finished = CompletableDeferred<Unit>()
        var progress = 0
        tests.start { owner ->
            started.complete(Unit)
            // 模拟已发出的同步 HTTP 请求在取消后才返回。
            withContext(NonCancellable) {
                releaseOld.await()
                tests.publish(owner) { progress = 99 }
                finished.complete(Unit)
            }
        }
        started.await()
        tests.cancel { progress = 0 }
        tests.start { owner ->
            tests.publish(owner) { progress = 1 }
            releaseOld.complete(Unit)
            finished.await()
        }
        finished.await()
        assertEquals(1, progress)
    }
}
