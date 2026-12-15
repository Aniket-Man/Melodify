package com.aniket.melodify.app.data.audiobook

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE, application = Application::class)
class BookOfflinePlanTest {
    @Test fun checkpointsSurviveReopeningAndAStaleWorkerHasNoOwnership() {
        val context = RuntimeEnvironment.getApplication()
        val first = BookOfflinePlans(context)
        val plan = BookOfflinePlan("pdf-fixture", "token-1", "bn", "local", null, true, false,
            phase = OfflinePhase.PAUSED, done = 12, total = 30)
        first.put(plan)
        val reopened = BookOfflinePlans(context)
        assertEquals(plan, reopened.plans.value.getValue(plan.bookId))
        reopened.put(plan.copy(token = "token-2", phase = OfflinePhase.QUEUED))
        reopened.update(plan.bookId, "token-1") { it.copy(phase = OfflinePhase.COMPLETED, done = 30) }
        assertEquals(OfflinePhase.QUEUED, reopened.plans.value.getValue(plan.bookId).phase)
        assertEquals(12, reopened.plans.value.getValue(plan.bookId).done)
    }

    @Test fun wholeBookStartsAtTheKnownFirstReadableSourcePage() {
        val book = Audiobook("pdf", "Fixture", "Author", "bn", document = "content://fixture", pages = 30, firstReadablePage = 2)
        assertEquals(2..29, offlineIndices(book, null))
        assertEquals(0..0, offlineIndices(book, 0))
    }
}
