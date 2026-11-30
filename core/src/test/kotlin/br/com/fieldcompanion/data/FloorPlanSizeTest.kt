package br.com.fieldcompanion.data

import br.com.fieldcompanion.data.model.FloorPlan
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A plan with zero width must not be scaled (MapsScreen divided by plan.widthPx). */
class FloorPlanSizeTest {

    private fun plan(w: Int, h: Int, tile: Int) = FloorPlan(1, 1, null, "P", w, h, tile, null)

    @Test fun `normal plan fits the view width`() {
        val p = plan(20, 26, 20)
        assertTrue(p.hasSize)
        assertEquals(1080f / 400f, p.fitScale(1080f)!!, 0.0001f)
    }

    @Test fun `zero width, height or tile size has no scale`() {
        for (p in listOf(plan(0, 26, 20), plan(20, 0, 20), plan(20, 26, 0))) {
            assertFalse(p.hasSize)
            assertNull(p.fitScale(1080f))
        }
    }

    @Test fun `zero view width has no scale`() {
        assertNull(plan(20, 26, 20).fitScale(0f))
    }
}
