package com.aniket.melodify.app.ui.audiobook

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.aniket.melodify.app.data.audiobook.Audiobook
import com.aniket.melodify.app.data.audiobook.BookHeading
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PdfStartDialogTest {
    @get:Rule val compose = createComposeRule()

    @Test fun selectingAChapterWaitsForExplicitConfirmation() {
        val called = AtomicInteger(-1)
        compose.setContent {
            MaterialTheme {
                PdfStartDialog(Audiobook("a", "Fixture", "", "en", document = "fixture", pages = 30,
                    firstReadablePage = 2, headings = listOf(BookHeading(3, "Chapter 1"), BookHeading(7, "Chapter 2"))),
                    dismiss = {}, onStart = called::set)
            }
        }
        compose.onNodeWithText("Recommended · Page 4").assertExists()
        compose.onNodeWithText("Chapter 2 · Page 8").performClick()
        assertEquals(-1, called.get())
        compose.onNodeWithText("Start from page 8").performClick()
        assertEquals(7, called.get())
    }

    @Test fun aPdfWithoutOutlineCanStartAtAnyValidPageOrBeDismissed() {
        val called = AtomicInteger(-1)
        val dismissals = AtomicInteger(0)
        compose.setContent {
            MaterialTheme {
                PdfStartDialog(Audiobook("b", "Fixture", "", "en", document = "fixture", pages = 30),
                    dismiss = { dismissals.incrementAndGet() }, onStart = called::set)
            }
        }
        compose.onNodeWithText("This PDF has no linked contents. Choose any page.").assertExists()
        compose.onNodeWithText("Not now").performClick()
        assertEquals(1, dismissals.get())
        assertEquals(-1, called.get())
        val input = compose.onNode(hasSetTextAction())
        input.performTextReplacement("31")
        compose.onNodeWithText("Start from page …").assertIsNotEnabled()
        input.performTextReplacement("30")
        compose.onNodeWithText("Start from page 30").performClick()
        assertEquals(29, called.get())
    }
}
