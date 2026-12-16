package com.v2ray.ang.amelia

import android.content.pm.PackageInstaller
import com.v2ray.ang.amelia.AmeliaInstaller.Failure
import com.v2ray.ang.amelia.AmeliaInstaller.Owned
import com.v2ray.ang.amelia.AmeliaInstaller.Phase
import com.v2ray.ang.amelia.AmeliaInstaller.SessionView
import com.v2ray.ang.amelia.AmeliaInstaller.StartDecision
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class Amelia117InstallerTest {
    private val saved = Owned(42, 1000, awaitingConfirm = false)
    private val committed = SessionView(42, forUs = true, active = false, committed = true)

    @Test
    fun restoredCommitPreventsDoubleInstall() {
        val restored = Owned.decode(saved.encode())
        assertEquals(saved, restored)
        val phase = AmeliaInstaller.phase(restored, listOf(committed), 2000)
        assertEquals(Phase.INSTALLING, phase)
        assertEquals(StartDecision.ALREADY_RUNNING, AmeliaInstaller.decideStart(phase, false))
        assertEquals(Phase.IDLE, AmeliaInstaller.phase(restored, listOf(committed.copy(forUs = false)), 2000))
    }

    @Test
    fun noPersistedSessionInPriorReleaseAndInvalidRecordsAreSafe() {
        listOf(null, "", "123456789", "-1:1000:true", "1:0:false", "2:55:maybe", "2:55:true:extra")
            .forEach { assertNull(Owned.decode(it)) }
    }

    @Test
    fun confirmationSurvivesProcessDeathUntilExplicitTap() {
        val restored = Owned.decode(saved.copy(awaitingConfirm = true).encode())
        val phase = AmeliaInstaller.phase(restored, listOf(committed), 10 * AmeliaInstaller.STUCK_MS)
        assertEquals(Phase.AWAITING_CONFIRM, phase)
        assertFalse(AmeliaInstaller.settle(phase).abandonOwned)
        assertEquals(StartDecision.NEW_SESSION, AmeliaInstaller.decideStart(phase, false))
        assertEquals(StartDecision.REOPEN_CONFIRM, AmeliaInstaller.decideStart(phase, true))
    }

    @Test
    fun activeInstallationSurvivesTimeout() {
        val active = committed.copy(active = true)
        assertEquals(Phase.INSTALLING, AmeliaInstaller.phase(saved, listOf(active), 10 * AmeliaInstaller.STUCK_MS))
        assertEquals(Phase.INSTALLING, AmeliaInstaller.phase(saved.copy(awaitingConfirm = true), listOf(active), 2000, false))
        assertEquals(Phase.STUCK, AmeliaInstaller.phase(saved, listOf(committed), 10 * AmeliaInstaller.STUCK_MS))
    }

    @Test
    fun onlyCurrentResultCanChangeInstallOrVpnState() {
        assertEquals(Phase.IDLE, AmeliaInstaller.phase(saved, emptyList(), 2000))
        assertTrue(AmeliaInstaller.acceptsStatus(saved, 42, emptySet()))
        assertFalse(AmeliaInstaller.acceptsStatus(saved, 42, setOf(42)))
        assertFalse(AmeliaInstaller.acceptsStatus(saved, 41, emptySet()))
        assertFalse(AmeliaInstaller.acceptsStatus(saved, -1, emptySet()))
        assertFalse(AmeliaInstaller.acceptsStatus(null, 42, emptySet()))
    }

    @Test
    fun destroyedIsRetryableAndDoesNotLaunchAnUnverifiedFallback() {
        val text = "INSTALL_FAILED_INTERNAL_ERROR: Session destroyed"
        val failure = AmeliaInstaller.classify(PackageInstaller.STATUS_FAILURE, text)
        assertEquals(Failure.DESTROYED, failure)
        val reaction = AmeliaInstaller.reaction(failure)
        assertFalse(reaction.systemInstaller)
        assertFalse(reaction.helpScreen)
        assertFalse(reaction.playProtectScreen)
        assertEquals("update", reaction.report)
        assertEquals(Failure.REFUSED, AmeliaInstaller.classify(PackageInstaller.STATUS_FAILURE_BLOCKED, text))
        assertEquals(Failure.CANCELLED, AmeliaInstaller.classify(PackageInstaller.STATUS_FAILURE_ABORTED, text))
        assertEquals(Failure.OTHER, AmeliaInstaller.classify(PackageInstaller.STATUS_FAILURE, "INSTALL_FAILED_INTERNAL_ERROR"))
    }
}
