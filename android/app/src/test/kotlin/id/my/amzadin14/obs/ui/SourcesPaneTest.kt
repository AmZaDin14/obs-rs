package id.my.amzadin14.obs.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SourcesPaneTest {
    @Test
    fun isSlideShowInputKindMatchesSlideshowAndV2Only() {
        assertTrue(isSlideShowInputKind("slideshow"))
        assertTrue(isSlideShowInputKind("slideshow_v2"))

        assertFalse(isSlideShowInputKind(null))
        assertFalse(isSlideShowInputKind(""))
        assertFalse(isSlideShowInputKind("image_source"))
        assertFalse(isSlideShowInputKind("ffmpeg_source"))
        assertFalse(isSlideShowInputKind("slideshow_v3"))
    }
}
