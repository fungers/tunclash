package com.mihomo.tproxy

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StoppedAlertTest {

    @Test
    fun crashAlertCanBeClearedWhenCoreIsRunningAgain() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadow = shadowOf(nm)

        assertTrue(HandoffNotifier.show(app, "内核异常退出 · 已恢复直连，可重新开启代理", critical = true))
        assertEquals(1, shadow.allNotifications.size)

        HandoffNotifier.clearStoppedAlert(app)
        assertTrue(shadow.allNotifications.isEmpty())
    }

    @Test
    fun normalHandoffBroadcastClearsStaleStoppedAlert() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val nm = app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadow = shadowOf(nm)

        assertTrue(HandoffNotifier.show(app, "内核异常退出 · 已恢复直连", critical = true))
        assertEquals(1, shadow.allNotifications.size)

        HandoffNotifyReceiver().onReceive(
            app,
            Intent(app, HandoffNotifyReceiver::class.java)
                .putExtra(HandoffNotifyReceiver.EXTRA_CLEAR_STOPPED, true)
        )
        assertTrue(shadow.allNotifications.isEmpty())

        assertTrue(HandoffNotifier.show(app, "内核异常退出 · 已恢复直连", critical = true))
        HandoffNotifyReceiver().onReceive(
            app,
            Intent(app, HandoffNotifyReceiver::class.java)
                .putExtra(HandoffNotifyReceiver.EXTRA_MESSAGE, "已切换至 Wi-Fi · 已秒速重连")
                .putExtra(HandoffNotifyReceiver.EXTRA_CRITICAL, false)
        )
        assertEquals(1, shadow.allNotifications.size)
        val text = shadow.allNotifications.first().extras.getCharSequence("android.text")?.toString()
        assertEquals("已切换至 Wi-Fi · 已秒速重连", text)
    }

    @Test
    fun shortChipTextMatchesNetworkAndAlertType() {
        assertEquals("已切 Wi-Fi", HandoffNotifier.shortChipText("已切换至 Wi-Fi · 已秒速重连", critical = false))
        assertEquals("已切 5G", HandoffNotifier.shortChipText("已切换至 5G · 已秒速重连", critical = false))
        assertEquals("已切蜂窝", HandoffNotifier.shortChipText("已切换至移动网络 · 已秒速重连", critical = false))
        assertEquals("已切有线", HandoffNotifier.shortChipText("已切换至以太网 · 已秒速重连", critical = false))
        assertEquals("已重连", HandoffNotifier.shortChipText("已重连", critical = false))
        assertEquals("代理已停", HandoffNotifier.shortChipText("内核异常退出 · 已恢复直连", critical = true))
    }

    @Test
    fun promotedNotificationsDisabledBelowApi36() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertFalse(HandoffNotifier.canPostPromoted(app))
    }
}
