package com.emaginator.app.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReframeGeometryTest {

    /** A portrait Open Gate clip as shown on screen: 3:4. */
    private val w = 2160
    private val h = 2880

    @Test fun everyShapeHasTheRightAspectAndFits() {
        for (shape in Reframe.Shape.entries) {
            val f = Reframe.frameFor(w, h, shape, 0.5f, 0.5f)
            assertTrue("$shape inside", f.left >= 0f && f.top >= 0f && f.right <= 1f && f.bottom <= 1f)
            val aspect = (f.width * w) / (f.height * h)
            assertEquals("$shape aspect", shape.ratio, aspect, 0.002f)
            // Largest possible: it touches both sides or both top and bottom.
            assertTrue("$shape is as big as it can be", f.width > 0.999f || f.height > 0.999f)
        }
    }

    @Test fun tallFromPortraitOpenGateKeepsFullHeight() {
        val f = Reframe.frameFor(w, h, Reframe.Shape.Tall, 0.5f, 0.5f)
        assertEquals(1f, f.height, 1e-4f)
        val (ow, oh) = Reframe.outputSize(w, h, f)
        assertEquals(2880, oh)
        assertEquals(1620, ow)
    }

    @Test fun frameIsClampedInsideWhenDraggedPastTheEdge() {
        val f = Reframe.frameFor(w, h, Reframe.Shape.Wide, 0.5f, -3f)
        assertEquals(0f, f.top, 1e-5f)
        val g = Reframe.frameFor(w, h, Reframe.Shape.Wide, 0.5f, 9f)
        assertEquals(1f, g.bottom, 1e-5f)
    }

    @Test fun outputSizesAreEven() {
        for (shape in Reframe.Shape.entries) for (c in listOf(0.1f, 0.37f, 0.5f, 0.9f)) {
            val (ow, oh) = Reframe.outputSize(1441, 1081, Reframe.frameFor(1441, 1081, shape, c, c))
            assertEquals(0, ow % 2); assertEquals(0, oh % 2)
        }
    }
}
