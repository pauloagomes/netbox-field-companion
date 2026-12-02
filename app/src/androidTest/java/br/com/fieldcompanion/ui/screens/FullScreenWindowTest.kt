package br.com.fieldcompanion.ui.screens

import android.app.Dialog
import android.os.Build
import android.view.ContextThemeWrapper
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import br.com.fieldcompanion.ui.components.useWholeScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The full-screen map's dialog window must cover exactly the screen (bug: card and buttons cut at
 * the bottom, black band at the top, on a phone with a camera cutout).
 */
@RunWith(AndroidJUnit4::class)
class FullScreenWindowTest {

    @Test fun theFullScreenMapWindowUsesTheWholeScreenIncludingTheCutout() {
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val context = ContextThemeWrapper(activity, android.R.style.Theme_Material_NoActionBar)
                val dialog = Dialog(context)
                try {
                    dialog.setContentView(FrameLayout(context))
                    // Compose also installs the decor before the full-screen side effect runs.
                    // A floating window can reset its size to WRAP_CONTENT when installing its decor.
                    dialog.show()
                    val window = requireNotNull(dialog.window)
                    val decor = window.decorView
                    assertTrue("Expected a showing dialog", dialog.isShowing)

                    useWholeScreen(window, immersive = true)

                    // Read the parameters dispatched to the decor registered with WindowManager.
                    val layout = decor.layoutParams as WindowManager.LayoutParams
                    assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, layout.width)
                    assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, layout.height)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        assertEquals(
                            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES,
                            layout.layoutInDisplayCutoutMode,
                        )
                    }
                } finally {
                    dialog.dismiss()
                }
            }
        }
    }
}
