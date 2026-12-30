package pe.oro.zerolag.util

import android.content.Context
import android.provider.Settings

/**
 * Ajusta las 3 escalas de animación del sistema. Requiere WRITE_SECURE_SETTINGS,
 * concedido una sola vez por ADB desde una PC:
 *   adb shell pm grant pe.oro.zerolag android.permission.WRITE_SECURE_SETTINGS
 * Sin ese permiso, applyScale() devuelve false (la UI guía al usuario).
 */
object AnimationTuner {

    const val ADB_GRANT_COMMAND =
        "adb shell pm grant pe.oro.zerolag android.permission.WRITE_SECURE_SETTINGS"

    fun applyScale(context: Context, scale: Float): Boolean = try {
        val cr = context.contentResolver
        Settings.Global.putFloat(cr, Settings.Global.WINDOW_ANIMATION_SCALE, scale)
        Settings.Global.putFloat(cr, Settings.Global.TRANSITION_ANIMATION_SCALE, scale)
        Settings.Global.putFloat(cr, Settings.Global.ANIMATOR_DURATION_SCALE, scale)
        true
    } catch (_: SecurityException) {
        false
    }

    fun currentScale(context: Context): Float = try {
        Settings.Global.getFloat(
            context.contentResolver,
            Settings.Global.WINDOW_ANIMATION_SCALE,
            1f
        )
    } catch (_: Exception) {
        1f
    }
}
