package com.aniket.melodify.app.data.local

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.aniket.melodify.app.data.canvas.LoopFramingMode
import com.aniket.melodify.app.data.canvas.LoopEngineMode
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
            val saved = LoopVideoSettings(framing = LoopFramingMode.MANUAL, quality = 2160, zoom = 1.4f, horizontal = .4f,
                engine = LoopEngineMode.ADVANCED, sourceQualityBoost = true, prefetchCount = 10, prefetchOverCellular = true, cacheLimitMb = 2048, preferRemovableCache = true)
            prefs.setLoopVideoSettings(saved)
            val updated = withTimeout(5000) { prefs.settings.first { it.loopVideoSettings == saved } }
            assertThat(updated.loopVideoSettings).isEqualTo(saved)
            prefs.setSongLoopEnabled(false)
            val disabled = withTimeout(5000) { prefs.settings.first { !it.songLoopEnabled } }
            assertThat(disabled.canvasEnabled).isTrue()
            assertThat(disabled.loopVideoSettings).isEqualTo(saved)
        } finally { scope.cancel() }
    }

    @Test fun olderLoopSettingsAndCacheKeysRemainCompatible() {
        val old = LoopVideoSettings.decode("SMART|720|1.0|0.0|0.0|0.45|true|20|AUTO|ARTWORK|BALANCED|true|true")
        assertThat(old).isEqualTo(LoopVideoSettings())
        assertThat(old.cacheLimitMb).isEqualTo(512)
        val explicit = old.copy(cacheLimitMb = 1024, preferRemovableCache = true)
        assertThat(LoopVideoSettings.decode(explicit.encode())).isEqualTo(explicit)
        assertThat(explicit.fetchOptions.cacheKey("id")).isEqualTo(old.fetchOptions.cacheKey("id"))
        assertThat(old.fetchOptions.legacyCacheKey("id")).isEqualTo("mv-v5|720|20|BALANCED|true|true|id")
        assertThat(old.copy(engine = LoopEngineMode.CLASSIC).fetchOptions.cacheKey("id"))
            .isEqualTo("mv-v6|720|20|BALANCED|true|true|id")
        assertThat(old.fetchOptions.classicalCacheKey("id")).isNotEqualTo(old.fetchOptions.legacyCacheKey("id"))
        assertThat(old.fetchOptions.cacheKey("id")).isNotEqualTo(old.fetchOptions.legacyCacheKey("id"))
        assertThat(old.copy(engine = LoopEngineMode.ADVANCED).fetchOptions.cacheKey("id")).isNotEqualTo(old.fetchOptions.cacheKey("id"))
        assertThat(old.copy(engine = LoopEngineMode.CLASSIC).fetchOptions.analysisKey("id", "video"))
            .isNotEqualTo(old.fetchOptions.analysisKey("id", "video"))
        assertThat(old.copy(sourceQualityBoost = true).fetchOptions.cacheKey("id"))
            .isNotEqualTo(old.fetchOptions.cacheKey("id"))
    }

    @Test fun loopVideoSettingsAreSearchableInNowPlaying() {
        val entry = SettingsSearchIndex.allEntries.first { it.id == "appearance.loop_video_settings" }
        assertThat(entry.parentTab).isEqualTo(SettingsTab.NOW_PLAYING)
        assertThat(entry.keywords).contains("1080p")
    }
}
