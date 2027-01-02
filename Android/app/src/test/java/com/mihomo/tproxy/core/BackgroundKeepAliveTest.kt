package com.mihomo.tproxy.core

import android.app.Application
import android.content.Context
import android.os.PowerManager
import android.provider.Settings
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
class BackgroundKeepAliveTest {

    @Test
    fun reportsBatteryOptimizationStateFromPowerManager() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val pm = app.getSystemService(Context.POWER_SERVICE) as PowerManager
        val shadowPm = shadowOf(pm)

        assertFalse(BackgroundKeepAlive.isIgnoringBatteryOptimizations(app))
        shadowPm.setIgnoringBatteryOptimizations(app.packageName, true)
        assertTrue(BackgroundKeepAlive.isIgnoringBatteryOptimizations(app))
    }

    @Test
    fun launchesIgnoreBatteryOptimizationIntentWithPackageUri() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertTrue(BackgroundKeepAlive.requestIgnoreBatteryOptimizations(app))

        val launched = shadowOf(app).nextStartedActivity
        assertEquals(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, launched.action)
        assertEquals("package:${app.packageName}", launched.dataString)
    }

    @Test
    fun launchesAppDetailsAndOverlaySettingsIntents() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        assertTrue(BackgroundKeepAlive.openAppDetailsSettings(app))
        val details = shadowOf(app).nextStartedActivity
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, details.action)
        assertEquals("package:${app.packageName}", details.dataString)

        assertTrue(BackgroundKeepAlive.openOverlayPermissionSettings(app))
        val overlay = shadowOf(app).nextStartedActivity
        assertEquals(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, overlay.action)
        assertEquals("package:${app.packageName}", overlay.dataString)
    }

    @Test
    fun ctlScriptUsesLfAndSafeNetwatchExitStatus() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val raw = app.assets.open("ctl.sh").readBytes()
        assertFalse("ctl.sh must use LF line endings only", raw.contains('\r'.code.toByte()))
        val text = raw.toString(Charsets.UTF_8)
        assertTrue(text.contains("rmdir \"\$HANDOFF\" 2>/dev/null || true"))
        assertTrue(text.contains("remove_pidfile_if_matches \"\$WATCH_PIDF\" \"\$\$\""))
        assertFalse(text.contains("grep -Fq \"\$DIR/ctl.sh netwatch \""))
    }
}
