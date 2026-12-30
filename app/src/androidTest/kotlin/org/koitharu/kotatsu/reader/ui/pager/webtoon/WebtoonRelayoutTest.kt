package org.koitharu.kotatsu.reader.ui.pager.webtoon

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.widget.FrameLayout
import androidx.appcompat.view.ContextThemeWrapper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.davemorrissey.labs.subscaleview.ImageSource
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.koitharu.kotatsu.R

@RunWith(AndroidJUnit4::class)
class WebtoonRelayoutTest {

    @Test fun narrowingTallPageKeepsNestedConsumptionInRequestedDirection() = onMain {
        fixture { frame, image, layout ->
            image.scrollTo(2000)
            assertEquals(2000, image.getScroll())
            layout(50, 500)
            assertEquals(1000, image.getScrollRange())
            val consumed = frame.dispatchVerticalScroll(100)
            assertTrue("downward gesture consumed " + consumed, consumed in 0..100)
            assertTrue(image.getScroll() in 0..image.getScrollRange())
        }
    }

    @Test fun tallerViewportCannotAmplifyUpwardGesture() = onMain {
        fixture { frame, image, layout ->
            image.scrollTo(2400)
            layout(100, 1000)
            assertEquals(2000, image.getScrollRange())
            val consumed = frame.dispatchVerticalScroll(-100)
            assertTrue("upward gesture consumed " + consumed, consumed in -100..0)
            assertTrue(image.getScroll() in 0..image.getScrollRange())
        }
    }

    @Test fun unchangedGeometryConsumesOnlyRequestedMovement() = onMain {
        fixture { frame, image, layout ->
            image.scrollTo(500)
            layout(100, 500)
            assertEquals(100, frame.dispatchVerticalScroll(100))
            assertEquals(600, image.getScroll())
            assertEquals(-100, frame.dispatchVerticalScroll(-100))
            assertEquals(500, image.getScroll())
        }
    }

    @Test fun temporaryZeroSizeKeepsPositionForTheNextValidLayout() = onMain {
        fixture { _, image, layout ->
            image.scrollTo(2000)
            layout(0, 0)
            assertEquals(2000, image.getScroll())
            layout(100, 500)
            assertEquals(2000, image.getScroll())
        }
    }

    private fun fixture(block: (WebtoonFrameLayout, WebtoonImageView, (Int, Int) -> Unit) -> Unit) {
        val context = ContextThemeWrapper(InstrumentationRegistry.getInstrumentation().targetContext, R.style.Theme_Kotatsu)
        val frame = WebtoonFrameLayout(context)
        val image = WebtoonImageView(context).apply { id = R.id.ssiv }
        frame.addView(image, FrameLayout.LayoutParams(-1, -1))
        val bitmap = Bitmap.createBitmap(100, 3000, Bitmap.Config.ARGB_8888)
        val target = Bitmap.createBitmap(100, 1000, Bitmap.Config.ARGB_8888)
        val layout = { w: Int, h: Int ->
            frame.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY))
            frame.layout(0, 0, w, h)
            repeat(3) { frame.draw(Canvas(target)) }
            assertTrue(image.isReady)
        }
        try {
            image.setImage(ImageSource.cachedBitmap(bitmap))
            layout(100, 500)
            assertEquals(2500, image.getScrollRange())
            block(frame, image, layout)
        } finally { image.recycle(); target.recycle(); bitmap.recycle() }
    }

    private fun onMain(block: () -> Unit) = InstrumentationRegistry.getInstrumentation().runOnMainSync(block)
}
