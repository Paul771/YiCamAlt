// FILE: MiuiIntentHelperTest.kt
// VERSION: 0.1.0
// START_MODULE_CONTRACT
//   PURPOSE: Verify MiuiIntentHelper manufacturer detection, OEM intent fallback chains,
//     and SettingsStore miuiOnboardingDone persistence.
//   SCOPE: Robolectric + MockK unit tests for MiuiIntentHelper, InMemorySettingsStore, and PrefsSettingsStore.
//   DEPENDS: M-ONBOARDING (MiuiIntentHelper), M-CONFIG (SettingsStore, InMemorySettingsStore, PrefsSettingsStore)
//   LINKS: V-M-ONBOARDING, NOTF-05, T-09-07
//   ROLE: TEST
//   MAP_MODE: LOCALS
// END_MODULE_CONTRACT
package com.yicamalt.ui.onboarding

import android.app.Application
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.Settings
import androidx.test.core.app.ApplicationProvider
import com.yicamalt.config.InMemorySettingsStore
import com.yicamalt.config.PrefsSettingsStore
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

// START_MODULE_MAP
//   MiuiIntentHelperTest - Robolectric & MockK tests for MIUI device check, intent fallbacks, and onboarding flag.
// END_MODULE_MAP

// START_CHANGE_SUMMARY
//   LAST_CHANGE: v0.1.0 - Phase 09-03 (NOTF-05, T-09-07): created MiuiIntentHelperTest.
// END_CHANGE_SUMMARY

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class MiuiIntentHelperTest {

    @Test
    fun isMiuiDevice_matchesXiaomiCaseInsensitively() {
        assertTrue(MiuiIntentHelper.isMiuiDevice("Xiaomi"))
        assertTrue(MiuiIntentHelper.isMiuiDevice("xiaomi"))
        assertFalse(MiuiIntentHelper.isMiuiDevice("Google"))
    }

    @Test
    fun openAutostartSettings_fallsBackToAppDetailsOnActivityNotFoundOrSecurityException() {
        val contextNotFound = mockk<Context>(relaxed = true)
        every { contextNotFound.packageName } returns "com.yicamalt.test"
        val launchedNotFound = mutableListOf<Intent>()
        every { contextNotFound.startActivity(capture(launchedNotFound)) } answers {
            if (launchedNotFound.size == 1) throw ActivityNotFoundException("no miui activity")
        }

        assertTrue(MiuiIntentHelper.openAutostartSettings(contextNotFound))
        assertEquals(2, launchedNotFound.size)
        assertEquals("com.miui.securitycenter", launchedNotFound[0].component?.packageName)
        assertEquals(
            "com.miui.permcenter.autostart.AutoStartManagementActivity",
            launchedNotFound[0].component?.className,
        )
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, launchedNotFound[1].action)
        assertEquals("package:com.yicamalt.test", launchedNotFound[1].dataString)

        val contextSecurity = mockk<Context>(relaxed = true)
        every { contextSecurity.packageName } returns "com.yicamalt.test"
        val intentSlot = slot<Intent>()
        every { contextSecurity.startActivity(capture(intentSlot)) } answers {
            if (intentSlot.captured.component != null) throw SecurityException("denied")
        }

        assertTrue(MiuiIntentHelper.openAutostartSettings(contextSecurity))
        verify(exactly = 2) { contextSecurity.startActivity(any()) }
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, intentSlot.captured.action)
    }

    @Test
    fun openBatterySettings_fallsBackToAppDetailsAndNeverThrowsWhenBothFail() {
        val context = mockk<Context>(relaxed = true)
        every { context.packageName } returns "com.yicamalt.test"
        val launched = mutableListOf<Intent>()
        every { context.startActivity(capture(launched)) } answers {
            if (launched.size == 1) throw ActivityNotFoundException("no battery settings")
        }

        assertTrue(MiuiIntentHelper.openBatterySettings(context))
        assertEquals(2, launched.size)
        assertEquals(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, launched[0].action)
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, launched[1].action)

        val failingContext = mockk<Context>(relaxed = true)
        every { failingContext.packageName } returns "com.yicamalt.test"
        every { failingContext.startActivity(any()) } throws ActivityNotFoundException("none")

        assertFalse(MiuiIntentHelper.openBatterySettings(failingContext))
    }

    @Test
    fun settingsStores_persistMiuiOnboardingDoneDefaultFalse() {
        val inMemory = InMemorySettingsStore()
        assertFalse(inMemory.isMiuiOnboardingDone())
        inMemory.setMiuiOnboardingDone(true)
        assertTrue(inMemory.isMiuiOnboardingDone())

        val appContext = ApplicationProvider.getApplicationContext<Application>()
        val prefsStore = PrefsSettingsStore(appContext)
        assertFalse(prefsStore.isMiuiOnboardingDone())
        prefsStore.setMiuiOnboardingDone(true)
        assertTrue(PrefsSettingsStore(appContext).isMiuiOnboardingDone())
    }
}
