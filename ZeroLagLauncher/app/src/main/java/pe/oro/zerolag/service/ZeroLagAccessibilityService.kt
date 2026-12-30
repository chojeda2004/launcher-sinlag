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
import pe.oro.zerolag.data.LauncherPrefs
import pe.oro.zerolag.util.SystemOptimizer

class ZeroLagAccessibilityService : AccessibilityService() {

    private lateinit var prefs: LauncherPrefs
    private lateinit var audioManager: AudioManager
    private var overlayController: VolumeOverlayController? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile
    private var isBankingAppForeground = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        prefs = LauncherPrefs(this)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        overlayController = VolumeOverlayController(this) {
            triggerSplitScreen()
        }
        syncOverlayPreferences()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val pkg = event.packageName?.toString()
            if (prefs.isBankAutoHideEnabled && SystemOptimizer.isLikelyBankingApp(pkg)) {
                isBankingAppForeground = true
                overlayController?.hideAllForBanking()
            } else if (isBankingAppForeground && pkg != null && pkg != "com.android.systemui") {
                isBankingAppForeground = false
                syncOverlayPreferences()
            }
        }
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        super.onDestroy()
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
        return performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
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
            startActivity(intent1)
            mainHandler.postDelayed({
                performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
                mainHandler.postDelayed({
                    try {
                        startActivity(intent2)
                    } catch (_: Exception) {
                    }
                }, 480L)
            }, 380L)
        } catch (_: Exception) {
        }
    }

    companion object {
        @Volatile
        var instance: ZeroLagAccessibilityService? = null
            private set

        fun isRunning(): Boolean = instance != null
    }
}
