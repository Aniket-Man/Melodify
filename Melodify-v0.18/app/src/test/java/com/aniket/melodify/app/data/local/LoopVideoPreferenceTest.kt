package com.aniket.melodify.app.data.local

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.aniket.melodify.app.data.canvas.LoopFramingMode
import com.aniket.melodify.app.data.canvas.LoopVideoSettings
import com.aniket.melodify.app.ui.settings.SettingsSearchIndex
import com.aniket.melodify.app.ui.settings.SettingsTab
import com.google.common.truth.Truth.assertThat
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LoopVideoPreferenceTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun defaultAndPersistedQualityAreIndependentOfAlbumCanvasToggle() = runBlocking {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        try {
            val dataStore = PreferenceDataStoreFactory.create(scope = scope,
                produceFile = { File(tmp.root, "loop_video.preferences_pb") })
            val prefs = SettingsPreferences(dataStore, mockk<Context>(relaxed = true))
            assertThat(prefs.settings.first().loopVideoSettings.quality).isEqualTo(720)
            val saved = LoopVideoSettings(framing = LoopFramingMode.MANUAL, quality = 1080, zoom = 1.4f, horizontal = .4f)
            prefs.setLoopVideoSettings(saved)
            val updated = withTimeout(5000) { prefs.settings.first { it.loopVideoSettings == saved } }
            assertThat(updated.loopVideoSettings).isEqualTo(saved)
            prefs.setSongLoopEnabled(false)
            val disabled = withTimeout(5000) { prefs.settings.first { !it.songLoopEnabled } }
            assertThat(disabled.canvasEnabled).isTrue()
            assertThat(disabled.loopVideoSettings).isEqualTo(saved)
        } finally { scope.cancel() }
    }

    @Test fun loopVideoSettingsAreSearchableInNowPlaying() {
        val entry = SettingsSearchIndex.allEntries.first { it.id == "appearance.loop_video_settings" }
        assertThat(entry.parentTab).isEqualTo(SettingsTab.NOW_PLAYING)
        assertThat(entry.keywords).contains("1080p")
    }
}
