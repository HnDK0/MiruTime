package dev.mirutime.manga

/**
 * Classical stroke mask for the PP-OCRv6 detector: the DB output marks text *regions*, so inside
 * each tight line box the glyph pixels are split off with Otsu. The minority class is the text
 * in both cases (dark glyphs on a white bubble, light glyphs on dark art), which makes the erase
 * as complete as the NCNN segmentation mask without shipping a second model.
 */
internal object StrokeMask {

    /**
     * One flag per luminance pixel, true for the minority Otsu class (the glyph strokes).
     * Null when the box has no usable split (uniform art, fewer than 4 pixels).
     */
    fun minorityClass(lum: IntArray): BooleanArray? {
        if (lum.size < 4) return null
        val hist = IntArray(256)
        var sum = 0.0
        for (v in lum) {
            val g = v.coerceIn(0, 255)
            hist[g]++
            sum += g
        }
        val total = lum.size
        var sumB = 0.0
        var wB = 0
        var best = -1.0
        var threshold = -1
        for (t in 0..255) {
            wB += hist[t]
            if (wB == 0) continue
            val wF = total - wB
            if (wF == 0) break
            sumB += t * hist[t].toDouble()
            val mB = sumB / wB
            val mF = (sum - sumB) / wF
            val between = wB.toDouble() * wF * (mB - mF) * (mB - mF)
            if (between > best) {
                best = between
                threshold = t
            }
        }
        if (threshold < 0) return null
        var dark = 0
        for (v in lum) if (v.coerceIn(0, 255) <= threshold) dark++
        val light = total - dark
        if (dark == 0 || light == 0) return null
        val darkIsText = dark <= light
        return BooleanArray(total) { i ->
            val isDark = lum[i].coerceIn(0, 255) <= threshold
            if (darkIsText) isDark else !isDark
        }
    }
}
