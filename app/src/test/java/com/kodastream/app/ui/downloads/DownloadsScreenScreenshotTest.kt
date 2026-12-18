package com.kodastream.app.ui.downloads

import android.graphics.Bitmap
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.kodastream.app.data.DownloadStore
import com.kodastream.app.ui.theme.KodaStreamTheme
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders the downloads screen in a real Android graphics stack and writes PNGs
 * to app/build/screenshots, so the screen can be looked at without a device.
 * CI uploads that folder as an artifact.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ar-rSA-ldrtl-xxhdpi")
class DownloadsScreenScreenshotTest {

    @get:Rule
    val compose = createComposeRule()

    private fun record(
        id: String,
        title: String,
        season: Int?,
        episode: Int?,
        state: String,
        received: Long = 0,
        total: Long = 0,
        rate: Long = 0,
        error: String? = null,
        episodeTitle: String? = null,
    ) = DownloadStore.Download(
        id = id,
        apiName = "provider",
        url = "https://example.com/watch/$title",
        title = title,
        type = if (season != null) "series" else "movie",
        season = season,
        episode = episode,
        episodeTitle = episodeTitle,
        linkUrl = "https://example.com/file.mp4",
        fileName = "$title-$episode.mp4",
        state = state,
        receivedBytes = received,
        totalBytes = total,
        bytesPerSecond = rate,
        error = error,
        createdAt = 1_700_000_000_000,
    )

    private fun seed() {
        val context = RuntimeEnvironment.getApplication()
        DownloadStore.current(context).forEach { DownloadStore.remove(context, it.id) }
        listOf(
            record("t1e8", "Twinkling Watermelon", 1, 8, DownloadStore.STATE_DOWNLOADING,
                received = 420_000_000, total = 800_000_000, rate = 1_900_000, episodeTitle = "الحلقة 8"),
            record("t1e9", "Twinkling Watermelon", 1, 9, DownloadStore.STATE_QUEUED,
                total = 800_000_000, episodeTitle = "الحلقة 9"),
            record("t1e10", "Twinkling Watermelon", 1, 10, DownloadStore.STATE_PAUSED,
                received = 148_000_000, total = 800_000_000, episodeTitle = "الحلقة 10"),
            record("t1e11", "Twinkling Watermelon", 1, 11, DownloadStore.STATE_FAILED,
                error = "HTTP 403", episodeTitle = "الحلقة 11"),
            record("t2e15", "Queen of Tears", 1, 15, DownloadStore.STATE_DONE,
                received = 900_000_000, total = 900_000_000, episodeTitle = "الحلقة 15"),
            record("t2e16", "Queen of Tears", 1, 16, DownloadStore.STATE_DONE,
                received = 780_000_000, total = 780_000_000, episodeTitle = "الحلقة 16"),
        ).forEach { DownloadStore.enqueue(context, it) }
    }

    private fun showScreen() {
        compose.setContent {
            KodaStreamTheme(darkTheme = true, colorPalette = "lavender", amoledDark = true) {
                DownloadsScreen(
                    contentPadding = PaddingValues(0.dp),
                    onBack = {},
                    onOpenItem = {},
                    onResume = {},
                )
            }
        }
        compose.waitForIdle()
    }

    private fun capture(name: String) {
        val bitmap: Bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        val dir = File("build/screenshots").apply { mkdirs() }
        File(dir, name).outputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
    }

    @Test
    fun activeTab() {
        seed()
        showScreen()
        capture("downloads-active.png")
    }

    @Test
    fun completedTab() {
        seed()
        showScreen()
        compose.onNodeWithText("مكتمل", substring = true).performClick()
        compose.waitForIdle()
        capture("downloads-completed.png")
    }
}
