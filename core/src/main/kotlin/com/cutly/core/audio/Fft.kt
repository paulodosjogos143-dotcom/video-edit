package com.cutly.core.audio

/**
 * In-place iterative radix-2 FFT for real signals. Pure Kotlin so beat
 * detection can run (and be tested) anywhere.
 */
object Fft {

    /**
     * Transforms [real]/[imag] arrays (length must be a power of two) in place.
     */
    fun transform(real: FloatArray, imag: FloatArray) {
        val n = real.size
        require(n == imag.size && n > 0 && (n and (n - 1)) == 0) {
            "FFT size must be a power of two (got $n)"
        }
        // Bit reversal permutation.
        var j = 0
        for (i in 0 until n - 1) {
            if (i < j) {
                val tr = real[i]; real[i] = real[j]; real[j] = tr
                val ti = imag[i]; imag[i] = imag[j]; imag[j] = ti
            }
            var m = n shr 1
            while (m in 1..j) {
                j -= m
                m = m shr 1
            }
            j += m
        }
        // Danielson-Lanczos.
        var len = 2
        while (len <= n) {
            val ang = -2.0 * Math.PI / len
            val wRe = Math.cos(ang).toFloat()
            val wIm = Math.sin(ang).toFloat()
            var i = 0
            while (i < n) {
                var curRe = 1f
                var curIm = 0f
                val half = len shr 1
                for (k in 0 until half) {
                    val idx = i + k
                    val idx2 = idx + half
                    val vRe = real[idx2] * curRe - imag[idx2] * curIm
                    val vIm = real[idx2] * curIm + imag[idx2] * curRe
                    real[idx2] = real[idx] - vRe
                    imag[idx2] = imag[idx] - vIm
                    real[idx] += vRe
                    imag[idx] += vIm
                    val nRe = curRe * wRe - curIm * wIm
                    curIm = curRe * wIm + curIm * wRe
                    curRe = nRe
                }
                i += len
            }
            len = len shl 1
        }
    }
}
