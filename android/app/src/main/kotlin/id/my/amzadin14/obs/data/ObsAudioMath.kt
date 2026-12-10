package id.my.amzadin14.obs.data

import java.util.Locale
import kotlin.math.cbrt
import kotlin.math.log10
import kotlin.math.pow

/**
 * Pure-Kotlin mirror of `obs-core`'s cubic fader and dB helpers for Compose Previews and
 * JVM unit tests where `libobs_core.so` is not loaded.
 */
object ObsAudioMath {
    fun faderPosToMul(pos: Float): Float =
        if (pos.isNaN()) 0f else pos.coerceIn(0f, 1f).pow(3)

    fun mulToFaderPos(mul: Float): Float =
        if (mul.isNaN() || mul <= 0f) 0f else cbrt(mul.coerceIn(0f, 1f))

    fun mulToDb(mul: Float): Float =
        if (mul.isNaN() || mul <= 0f) Float.NEGATIVE_INFINITY else 20f * log10(mul)

    fun mulToMeterFraction(mul: Float): Float {
        if (mul.isNaN() || mul <= 0f) return 0f
        return ((mulToDb(mul) + 60f) / 60f).coerceIn(0f, 1f)
    }

    fun formatDb(db: Float): String =
        if (!db.isFinite() || db <= -96f) "-∞" else String.format(Locale.US, "%.1f dB", db)
}
