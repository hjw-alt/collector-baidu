package com.tigercode.evcollector.recovery

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BaiduRestReopenerTest {
    private class Phone {
        var active = true
        var screenReady = true
        var foreground = false
        val calls = mutableListOf<String>()
        var normal: () -> Unit = {}
        var privileged: suspend () -> BaiduRestReopener.StartResult = {
            BaiduRestReopener.StartResult(true, "accepted")
        }
        var wait: suspend () -> Boolean = { foreground = true; true }

        suspend fun reopen() = BaiduRestReopener.reopen(
            canResume = { active }, screenReady = { screenReady }, mapInForeground = { foreground },
            launchNormally = { calls += "normal"; normal() },
            launchWithShizuku = { calls += "shizuku"; privileged() },
            awaitMapForeground = { calls += "confirm"; wait() },
        )
    }

    @Test fun alreadyVisibleMapNeedsNoLaunch() = runBlocking {
        val phone = Phone().apply { foreground = true }
        assertTrue(phone.reopen().opened)
        assertTrue(phone.calls.isEmpty())
    }

    @Test fun normalLaunchIsEnoughOnlyWhenMapIsConfirmed() = runBlocking {
        val phone = Phone().apply { normal = { foreground = true } }
        val result = phone.reopen()
        assertTrue(result.opened)
        assertFalse(result.usedShizuku)
        assertEquals(listOf("normal"), phone.calls)
    }

    @Test fun silentlyBlockedNormalLaunchUsesShizukuAndConfirmsForeground() = runBlocking {
        val phone = Phone()
        val result = phone.reopen()
        assertTrue(result.opened)
        assertTrue(result.usedShizuku)
        assertEquals(listOf("normal", "shizuku", "confirm"), phone.calls)
    }

    @Test fun acceptedPrivilegedIntentWithoutForegroundCannotEndRest() = runBlocking {
        val phone = Phone().apply { wait = { false } }
        val result = phone.reopen()
        assertFalse(result.opened)
        assertTrue(result.usedShizuku)
        assertEquals(listOf("normal", "shizuku", "confirm"), phone.calls)
    }

    @Test fun rejectedPrivilegedRequestDoesNotClaimRecovery() = runBlocking {
        val phone = Phone().apply { privileged = { BaiduRestReopener.StartResult(false, "permission lost") } }
        val result = phone.reopen()
        assertFalse(result.opened)
        assertEquals("permission lost", result.message)
        assertEquals(listOf("normal", "shizuku"), phone.calls)
    }

    @Test fun screenOffOrLockedDoesNotLaunchAnything() = runBlocking {
        val phone = Phone().apply { screenReady = false }
        assertFalse(phone.reopen().opened)
        assertTrue(phone.calls.isEmpty())
    }

    @Test fun stoppedCollectionDoesNotLaunchAnything() = runBlocking {
        val phone = Phone().apply { active = false }
        assertFalse(phone.reopen().opened)
        assertTrue(phone.calls.isEmpty())
    }

    @Test fun manualOrFleetStopDuringNormalLaunchPreventsFallback() = runBlocking {
        val phone = Phone().apply { normal = { active = false } }
        assertFalse(phone.reopen().opened)
        assertEquals(listOf("normal"), phone.calls)
    }

    @Test fun lockingDuringNormalLaunchPreventsPrivilegedStart() = runBlocking {
        val phone = Phone().apply { normal = { screenReady = false } }
        assertFalse(phone.reopen().opened)
        assertEquals(listOf("normal"), phone.calls)
    }

    @Test fun stopDuringShizukuBindingPreventsForegroundWaitAndResume() = runBlocking {
        val phone = Phone().apply {
            privileged = { active = false; BaiduRestReopener.StartResult(true, "accepted") }
        }
        assertFalse(phone.reopen().opened)
        assertEquals(listOf("normal", "shizuku"), phone.calls)
    }

    @Test fun stopDuringForegroundConfirmationCannotStartNewCycle() = runBlocking {
        val phone = Phone().apply { wait = { foreground = true; active = false; true } }
        assertFalse(phone.reopen().opened)
    }

    @Test fun foregroundChangeAfterWaitCannotClaimRecovery() = runBlocking {
        val phone = Phone().apply { wait = { foreground = false; true } }
        assertFalse(phone.reopen().opened)
    }

    @Test fun normalLaunchExceptionStillAllowsPrivilegedFallback() = runBlocking {
        val phone = Phone().apply { normal = { throw SecurityException("background blocked") } }
        assertTrue(phone.reopen().opened)
        assertEquals(listOf("normal", "shizuku", "confirm"), phone.calls)
    }

    @Test fun cancellationNeverBecomesAnotherLaunchAttempt() = runBlocking {
        val phone = Phone().apply { normal = { throw CancellationException("stopped") } }
        try {
            phone.reopen()
            fail("cancellation should propagate")
        } catch (_: CancellationException) {
            assertEquals(listOf("normal"), phone.calls)
        }
    }
}
