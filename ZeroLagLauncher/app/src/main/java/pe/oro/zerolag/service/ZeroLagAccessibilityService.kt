package pe.oro.zerolag.service

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.widget.Toast
import pe.oro.zerolag.data.LauncherPrefs
import pe.oro.zerolag.util.SubZeroVolume
import pe.oro.zerolag.util.SystemOptimizer

class ZeroLagAccessibilityService : AccessibilityService() {

    private lateinit var prefs: LauncherPrefs
    private lateinit var audioManager: AudioManager
    private var overlayController: VolumeOverlayController? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var isBankingAppForeground = false

    // --- Pantalla dividida guiada por eventos (sin delays ciegos) ---
    private var pendingSplitPkg1: String? = null
    private var pendingSplitIntent2: Intent? = null
    private val splitFallbackRunnable = Runnable {
        if (pendingSplitPkg1 != null) attemptSplitNow()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        prefs = LauncherPrefs(this)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        overlayController = VolumeOverlayController(this) {
            triggerSplitScreen()
        }
        if (prefs.isUltraLowEnabled) SubZeroVolume.enable()
        syncOverlayPreferences()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return

        // App 1 del par ya abrió su ventana -> momento exacto de dividir
        if (pkg == pendingSplitPkg1) {
            attemptSplitNow()
        }

        if (prefs.isBankAutoHideEnabled && SystemOptimizer.isLikelyBankingApp(pkg)) {
            isBankingAppForeground = true
            overlayController?.hideAllForBanking()
        } else if (isBankingAppForeground && pkg != "com.android.systemui") {
            isBankingAppForeground = false
            syncOverlayPreferences()
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        super.onDestroy()
        clearPendingSplit()
        overlayController?.destroy()
        overlayController = null
        instance = null
    }

    override fun onKeyEvent(event: KeyEvent?): Boolean {
        if (event == null) return super.onKeyEvent(event)
        val keyCode = event.keyCode
        if (keyCode != KeyEvent.KEYCODE_VOLUME_UP && keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) {
            return super.onKeyEvent(event)
        }
        // En llamadas (normales o VoIP) el volumen es del auricular: dejar pasar al sistema
        if (audioManager.mode == AudioManager.MODE_IN_CALL ||
            audioManager.mode == AudioManager.MODE_IN_COMMUNICATION
        ) {
            return super.onKeyEvent(event)
        }
        if (!prefs.isCustomVolumeEnabled || isBankingAppForeground || !Settings.canDrawOverlays(this)) {
            return super.onKeyEvent(event)
        }

        if (event.action == KeyEvent.ACTION_DOWN) {
            val cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
            val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val delta = if (keyCode == KeyEvent.KEYCODE_VOLUME_UP) +1 else -1
            val next = (cur + delta).coerceIn(0, max)
            audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, next, 0)
            overlayController?.showVolumeHud()
        }
        return true
    }

    fun syncOverlayPreferences() {
        if (!::prefs.isInitialized) return
        val shouldShowEdge = prefs.isEdgeHandleEnabled && !isBankingAppForeground
        overlayController?.setEdgeHandleVisible(shouldShowEdge)
    }

    fun showVolumeOverlayNow() {
        overlayController?.showVolumeHud()
    }

    fun triggerSplitScreen(): Boolean {
        val ok = performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
        if (!ok) {
            // Respaldo: MyOS rechazó el split directo -> abrir Recientes
            performGlobalAction(GLOBAL_ACTION_RECENTS)
            Toast.makeText(
                this,
                "MyOS bloqueó el split directo. En Recientes: toca el ícono de la app → Pantalla dividida",
                Toast.LENGTH_LONG
            ).show()
        }
        return ok
    }

    fun expandNotifications(): Boolean {
        return performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
    }

    fun launchSplitPairAutomatic(pkg1: String, pkg2: String) {
        val intent1 = packageManager.getLaunchIntentForPackage(pkg1) ?: return
        val intent2 = packageManager.getLaunchIntentForPackage(pkg2) ?: return
        intent1.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        intent2.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or
                Intent.FLAG_ACTIVITY_MULTIPLE_TASK
        )
        try {
            clearPendingSplit()
            pendingSplitPkg1 = pkg1
            pendingSplitIntent2 = intent2
            startActivity(intent1)
            // Red de seguridad: si no llega el evento en 1.2 s, intentar igual
            mainHandler.postDelayed(splitFallbackRunnable, 1200L)
        } catch (_: Exception) {
            clearPendingSplit()
            Toast.makeText(this, "No se pudo abrir la primera app", Toast.LENGTH_SHORT).show()
        }
    }

    private fun attemptSplitNow() {
        val intent2 = pendingSplitIntent2 ?: return
        clearPendingSplit()
        val ok = performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
        if (!ok) {
            performGlobalAction(GLOBAL_ACTION_RECENTS)
            Toast.makeText(
                this,
                "MyOS bloqueó el split directo: en Recientes toca el ícono de la app → Pantalla dividida",
                Toast.LENGTH_LONG
            ).show()
            return
        }
        // Pequeña espera a que el sistema entre en modo dividido, luego app 2 al lado
        mainHandler.postDelayed({
            try {
                startActivity(intent2)
            } catch (_: Exception) {
                Toast.makeText(this, "No se pudo abrir la segunda app al lado", Toast.LENGTH_SHORT).show()
            }
        }, 300L)
    }

    private fun clearPendingSplit() {
        mainHandler.removeCallbacks(splitFallbackRunnable)
        pendingSplitPkg1 = null
        pendingSplitIntent2 = null
    }

    companion object {
        @Volatile
        var instance: ZeroLagAccessibilityService? = null
            private set

        fun isRunning(): Boolean = instance != null
    }
}
