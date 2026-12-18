package com.kodastream.app.ui.fx

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.kodastream.app.ui.theme.KodaStreamTheme
import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Proves the shared press effect actually responds to a finger: the same
 * surface is captured before and while it is pressed, and the two frames must
 * differ. Also writes both PNGs so the dip can be looked at.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "xxhdpi")
class FxPressScreenshotTest {

    @get:Rule
    val compose = createComposeRule()

    private fun capture(name: String): Bitmap {
        val bitmap: Bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        val dir = File("build/screenshots").apply { mkdirs() }
        File(dir, name).outputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        return bitmap
    }

    private fun differingPixels(a: Bitmap, b: Bitmap): Int {
        val width = minOf(a.width, b.width)
        val height = minOf(a.height, b.height)
        var count = 0
        for (y in 0 until height step 2) {
            for (x in 0 until width step 2) {
                if (a.getPixel(x, y) != b.getPixel(x, y)) count++
            }
        }
        return count
    }

    @Test
    fun pressingChangesWhatIsDrawn() {
        compose.setContent {
            KodaStreamTheme(darkTheme = true, colorPalette = "lavender", amoledDark = true) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Box(
                        modifier = Modifier
                            .size(200.dp)
                            .background(MaterialTheme.colorScheme.primary)
                            .fxPress(scaleDown = 0.90f, sound = false)
                            .clickable {},
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("press")
                    }
                }
            }
        }
        compose.waitForIdle()
        val idle = capture("press-idle.png")

        compose.onRoot().performTouchInput { down(center) }
        compose.waitForIdle()
        val pressed = capture("press-down.png")

        val changed = differingPixels(idle, pressed)
        assertTrue("pressing must change the frame, changed pixels = $changed", changed > 500)
    }
}
