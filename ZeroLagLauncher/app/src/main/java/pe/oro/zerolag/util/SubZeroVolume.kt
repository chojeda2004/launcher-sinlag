package pe.oro.zerolag.util

import android.media.audiofx.Equalizer

/**
 * "Ultra-bajo": atenúa la salida GLOBAL de audio (sesión 0) por debajo
 * del mínimo del sistema. Técnica sin root usada por apps de volumen preciso.
 * Nota: algunos ROM bloquean efectos globales; enable() devuelve false si falla.
 */
object SubZeroVolume {

    private var eq: Equalizer? = null

    val isActive: Boolean get() = eq != null

    fun enable(): Boolean {
        if (eq != null) return true
        return try {
            val e = Equalizer(0, 0) // prioridad 0, sesión 0 = mezcla global
            val min = e.bandLevelRange[0] // normalmente -1500 milibelios = -15 dB
            for (b in 0 until e.numberOfBands) {
                e.setBandLevel(b.toShort(), min)
            }
            e.enabled = true
            eq = e
            true
        } catch (_: Exception) {
            try { eq?.release() } catch (_: Exception) {}
            eq = null
            false
        }
    }

    fun disable() {
        try { eq?.release() } catch (_: Exception) {}
        eq = null
    }
}
