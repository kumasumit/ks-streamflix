package com.ks.streamflix.client

import com.ks.streamflix.client.settings.MemorySettings
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class StartAtLoginDefaultTest {
    private class System : DesktopSystem {
        var atLogin = false
        override val canStartAtLogin = true
        override fun isStartAtLogin() = atLogin
        override fun setStartAtLogin(on: Boolean) { atLogin = on }
        override fun keepAwake(on: Boolean) = Unit
    }

    @Test fun productionTurnsItOnOnce() {
        val system = System()
        val settings = MemorySettings()
        applyStartAtLoginDefault(system, settings, DesktopVariant(dev = false))
        assertTrue(system.atLogin)
        // The owner turns it off: it stays off.
        system.setStartAtLogin(false)
        applyStartAtLoginDefault(system, settings, DesktopVariant(dev = false))
        assertFalse(system.atLogin)
    }

    @Test fun aDevBuildNeverTurnsItOn() {
        val system = System()
        applyStartAtLoginDefault(system, MemorySettings(), DesktopVariant(dev = true))
        assertFalse(system.atLogin)
    }

    @Test fun aTransientFailureRetriesNextLaunchAndUserChoiceSurvivesUpgrade() {
        val failingSystem = object : DesktopSystem {
            var fail = true
            var atLogin = false
            override val canStartAtLogin = true
            override fun isStartAtLogin() = atLogin
            override fun setStartAtLogin(on: Boolean) {
                if (fail) error("reg write failed")
                atLogin = on
            }
            override fun keepAwake(on: Boolean) = Unit
        }
        val settings = MemorySettings()
        applyStartAtLoginDefault(failingSystem, settings, DesktopVariant(dev = false))
        assertFalse(failingSystem.atLogin)
        failingSystem.fail = false
        // Upgrade / relaunch retries because the first attempt did not succeed.
        applyStartAtLoginDefault(failingSystem, settings, DesktopVariant(dev = false))
        assertTrue(failingSystem.atLogin)
        // Relaunch/upgrade keeps it On when left On, and preserves Off if turned Off by the user.
        applyStartAtLoginDefault(failingSystem, settings, DesktopVariant(dev = false))
        assertTrue(failingSystem.atLogin)
        failingSystem.setStartAtLogin(false)
        applyStartAtLoginDefault(failingSystem, settings, DesktopVariant(dev = false))
        assertFalse(failingSystem.atLogin)
    }
}
