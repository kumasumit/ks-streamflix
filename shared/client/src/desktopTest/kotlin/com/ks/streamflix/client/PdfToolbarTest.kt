package com.ks.streamflix.client

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.ks.streamflix.client.document.PdfOpenResult
import com.ks.streamflix.client.document.PdfProblem
import com.ks.streamflix.client.document.PdfSession
import com.ks.streamflix.client.ui.PdfViewer
import com.ks.streamflix.client.ui.StreamflixTheme
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlinx.coroutines.Dispatchers

/** The PDF viewer's toolbar on a phone (SF-086: every control inside the screen, in both ways and at big text) and its page number (SF-087). */
@OptIn(ExperimentalTestApi::class)
class PdfToolbarTest {
    private fun session(pages: Int) = PdfSession(FakePdf(pages), Long.MAX_VALUE, Dispatchers.Unconfined) { PdfOpenResult.Failed(PdfProblem.BROKEN) }

    private val controls = listOf("pdfPrevious", "pdfPageIndicator", "pdfNext", "pdfZoomOut", "pdfZoom", "pdfZoomIn")

    // The language is the JVM's default locale: put it back, or the next test would read Hindi.
    private fun phone(width: Int, height: Int, fontScale: Float, language: String, pagesShare: Float) {
        val saved = java.util.Locale.getDefault()
        try { phoneIn(width, height, fontScale, language, pagesShare) } finally { java.util.Locale.setDefault(saved) }
    }

    private fun phoneIn(width: Int, height: Int, fontScale: Float, language: String, pagesShare: Float) = runDesktopComposeUiTest(width, height) {
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
                ProvideLanguage(language) { StreamflixTheme(isTv = false) { PdfViewer(session(12), isTv = false, focusPages = false) } }
            }
        }
        waitForIdle()
        for (tag in controls) {
            val b = onNodeWithTag(tag).getBoundsInRoot()
            assertTrue(b.left >= 0.dp && b.top >= 0.dp && b.right <= width.dp && b.bottom <= height.dp, "$tag $b is outside ${width}x$height at $fontScale in $language")
        }
        // The number opens "Go to page", and its field and button are inside too.
        onNodeWithTag("pdfPageIndicator").performClick()
        waitForIdle()
        for (tag in listOf("pdfJump", "pdfGo")) {
            val b = onNodeWithTag(tag).getBoundsInRoot()
            assertTrue(b.left >= 0.dp && b.right <= width.dp, "$tag $b is outside ${width}x$height at $fontScale in $language")
        }
        onNodeWithTag("pdfPageIndicator").performClick()
        waitForIdle()
        val pages = onNodeWithTag("pdfPages").getBoundsInRoot()
        assertTrue((pages.bottom - pages.top).value >= height * pagesShare, "the page gets ${pages.bottom - pages.top} of $height")
    }

    // issue: SF-086
    @Test fun portraitPhoneEnglish() = phone(360, 640, 1f, "en", 0.7f)
    // issue: SF-086
    @Test fun portraitPhoneBigTextHindi() = phone(360, 640, 2f, "hi", 0.4f)
    // issue: SF-086
    @Test fun portraitPhoneLargeText() = phone(360, 640, 1.3f, "en", 0.6f)
    // issue: SF-086
    @Test fun landscapePhoneEnglish() = phone(780, 360, 1f, "en", 0.7f)
    // issue: SF-086
    @Test fun landscapePhoneLargeTextHindi() = phone(780, 360, 1.3f, "hi", 0.5f)

    // issue: SF-087
    @Test fun thePageNumberIsThePageFillingMostOfTheView() = runDesktopComposeUiTest(1100, 700) {
        setContent { ProvideLanguage("en") { StreamflixTheme(isTv = false) { PdfViewer(session(12), isTv = false, focusPages = false) } } }
        waitForIdle()
        // A page is 1400 high in a view of about 650: scroll in steps, and each time the number must be the page at the view's middle.
        for (step in 1..14) {
            onNodeWithTag("pdfPages").performSemanticsAction(SemanticsActions.ScrollBy) { it(0f, 430f) }
            waitForIdle()
            val view = onNodeWithTag("pdfPages").getBoundsInRoot()
            val middle = (view.top + view.bottom) / 2
            val atMiddle = (0 until 12).first { i ->
                val node = onAllPages(i) ?: return@first false
                node.top <= middle && node.bottom >= middle
            }
            onNodeWithTag("pdfPageIndicator").assertTextContains("Page ${atMiddle + 1} of 12")
        }
    }

    private fun androidx.compose.ui.test.ComposeUiTest.onAllPages(i: Int) =
        onAllNodesWithTagOrNull("pdfPage$i")

    private fun androidx.compose.ui.test.ComposeUiTest.onAllNodesWithTagOrNull(tag: String) =
        if (onAllNodesWithTag(tag).fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty()) null
        else onNodeWithTag(tag).getBoundsInRoot()
}
