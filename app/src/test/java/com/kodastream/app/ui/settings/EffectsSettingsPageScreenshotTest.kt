package com.kodastream.app.ui.settings

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import com.kodastream.app.data.AppPrefs
import com.kodastream.app.fx.FxSettings
import com.kodastream.app.ui.theme.KodaStreamTheme
import java.io.File
import org.junit.After
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders the Motion & sound page in a real graphics stack and writes PNGs to
 * app/build/screenshots, so the page can be looked at without a device. CI
 * uploads that folder as an artifact.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ar-rSA-ldrtl-xxhdpi")
class EffectsSettingsPageScreenshotTest {

    @get:Rule
    val compose = createComposeRule()

    @After
    fun restoreDefaults() {
        AppPrefs.setFx(RuntimeEnvironment.getApplication(), FxSettings())
    }

    private fun show(settings: FxSettings) {
        val context = RuntimeEnvironment.getApplication()
        AppPrefs.setFx(context, settings)
        compose.setContent {
            KodaStreamTheme(darkTheme = true, colorPalette = "lavender", amoledDark = true) {
                EffectsSettingsPage(onBack = {})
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
    fun everyEffectOn() {
        show(FxSettings())
        capture("effects-on.png")
    }

    @Test
    fun masterSwitchOff() {
        show(FxSettings(master = false))
        capture("effects-master-off.png")
    }
}
