package com.mobilemail.data.preferences

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ProductivityPreferencesTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `dynamicColor defaults to true and persists toggle off`() = runTest {
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(tempFolder.root, "dynamic_color.preferences_pb") }
        )
        val prefs = PreferencesManager(dataStore)

        assertTrue(prefs.isDynamicColorEnabled())
        prefs.setDynamicColor(false)
        assertFalse(prefs.isDynamicColorEnabled())
    }

    @Test
    fun `themeMode defaults to SYSTEM and persists updates`() = runTest {
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(tempFolder.root, "theme_mode.preferences_pb") }
        )
        val prefs = PreferencesManager(dataStore)

        assertEquals(ThemeMode.SYSTEM, prefs.getThemeMode())
        prefs.setThemeMode(ThemeMode.DARK)
        assertEquals(ThemeMode.DARK, prefs.getThemeMode())
        prefs.setThemeMode(ThemeMode.LIGHT)
        assertEquals(ThemeMode.LIGHT, prefs.getThemeMode())
    }

    @Test
    fun `undoSendDelaySeconds defaults to 5 and clamps bounds`() = runTest {
        val dataStore = PreferenceDataStoreFactory.create(
            scope = backgroundScope,
            produceFile = { File(tempFolder.root, "undo_send.preferences_pb") }
        )
        val prefs = PreferencesManager(dataStore)

        assertEquals(PreferencesManager.DEFAULT_UNDO_SEND_DELAY_SECONDS, prefs.getUndoSendDelaySeconds())
        prefs.setUndoSendDelaySeconds(15L)
        assertEquals(15L, prefs.getUndoSendDelaySeconds())
        prefs.setUndoSendDelaySeconds(999L)
        assertEquals(30L, prefs.getUndoSendDelaySeconds())
        prefs.setUndoSendDelaySeconds(-5L)
        assertEquals(0L, prefs.getUndoSendDelaySeconds())
    }
}
