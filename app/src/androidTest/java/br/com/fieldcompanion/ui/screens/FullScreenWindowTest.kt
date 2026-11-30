package br.com.fieldcompanion.ui.screens

import android.app.Dialog
import android.os.Build
import android.view.ContextThemeWrapper
import android.view.ViewGroup
import android.view.WindowManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import br.com.fieldcompanion.ui.components.useWholeScreen
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The full-screen map's dialog window must cover exactly the screen (bug: card and buttons cut at
 * the bottom, black band at the top, on a phone with a camera cutout).
 */
@RunWith(AndroidJUnit4::class)
class FullScreenWindowTest {

    @Test fun theFullScreenMapWindowUsesTheWholeScreenIncludingTheCutout() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.runOnMainSync {
            val context = ContextThemeWrapper(instrumentation.targetContext, android.R.style.Theme_Material_NoActionBar)
            val window = Dialog(context).window!!
            useWholeScreen(window, immersive = true)
            val attributes = window.attributes
            assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, attributes.width)
            assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, attributes.height)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                assertEquals(WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES, attributes.layoutInDisplayCutoutMode)
            }
        }
    }
}
