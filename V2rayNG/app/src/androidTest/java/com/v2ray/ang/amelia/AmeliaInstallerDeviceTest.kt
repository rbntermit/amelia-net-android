package com.v2ray.ang.amelia

import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.v2ray.ang.handler.MmkvManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Emulator only. No APK is written or committed to PackageInstaller. */
@RunWith(AndroidJUnit4::class)
class AmeliaInstallerDeviceTest {
    @Test
    fun restoredRecordProtectsRealSessionAndIgnoresOldResult() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val installer = context.packageManager.packageInstaller
        val key = "amelia_install_session_v1"
        val before = MmkvManager.decodeSettingsString(key)
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        val id = installer.createSession(params)
        try {
            val saved = AmeliaInstaller.Owned(id, System.currentTimeMillis(), false)
            assertTrue(MmkvManager.encodeSettings(key, saved.encode()))
            assertEquals(AmeliaInstaller.Phase.INSTALLING, AmeliaInstaller.check(context))
            val stale = Intent().putExtra(PackageInstaller.EXTRA_SESSION_ID, id xor 1)
                .putExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_SUCCESS)
            AmeliaInstaller.StatusReceiver().handleStatus(context, stale)
            assertEquals(saved.encode(), MmkvManager.decodeSettingsString(key))
            val waiting = saved.copy(awaitingConfirm = true)
            assertTrue(MmkvManager.encodeSettings(key, waiting.encode()))
            val expected = if (installer.getSessionInfo(id)?.isActive == true) {
                AmeliaInstaller.Phase.INSTALLING
            } else {
                AmeliaInstaller.Phase.AWAITING_CONFIRM
            }
            assertEquals(expected, AmeliaInstaller.check(context))
            assertNotNull(installer.getSessionInfo(id))
        } finally {
            if (before == null) MmkvManager.removeSettings(listOf(key)) else MmkvManager.encodeSettings(key, before)
            installer.abandonSession(id)
        }
    }
}
