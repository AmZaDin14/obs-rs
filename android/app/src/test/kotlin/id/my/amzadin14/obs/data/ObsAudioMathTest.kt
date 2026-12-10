package id.my.amzadin14.obs.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ObsAudioMathTest {
    @Test
    fun cubicFaderAndDbFormattingMatchObsCore() {
        assertEquals(0f, ObsAudioMath.mulToFaderPos(0f), 1e-6f)
        assertEquals(1f, ObsAudioMath.mulToFaderPos(1f), 1e-6f)
        assertEquals(0.5f, ObsAudioMath.mulToFaderPos(0.125f), 1e-6f)
        assertEquals(0.125f, ObsAudioMath.faderPosToMul(0.5f), 1e-6f)
        assertTrue(ObsAudioMath.mulToDb(0f).isInfinite())
        assertEquals(0f, ObsAudioMath.mulToDb(1f), 1e-6f)
        assertEquals("-∞", ObsAudioMath.formatDb(Float.NEGATIVE_INFINITY))
        assertEquals("-∞", ObsAudioMath.formatDb(-100f))
        assertEquals("-18.1 dB", ObsAudioMath.formatDb(-18.06f))
    }
}
