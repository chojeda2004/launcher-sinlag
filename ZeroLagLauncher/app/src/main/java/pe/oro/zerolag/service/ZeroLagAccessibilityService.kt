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
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Toast
import pe.oro.zerolag.data.LauncherPrefs
import pe.oro.zerolag.util.SubZeroVolume
import pe.oro.zerolag.util.SystemOptimizer
import java.util.ArrayDeque

class ZeroLagAccessibilityService : AccessibilityService() {

    private lateinit var prefs: LauncherPrefs
    private lateinit var audioManager: AudioManager
    private var overlayController: VolumeOverlayController? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    @Volatile
    private var isBankingAppForeground = false

    @Volatile
    var lastForegroundPkg: String? = null
        private set

    // --- Split guiado por eventos ---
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
        lastForegroundPkg = pkg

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

    fun expandNotifications(): Boolean {
        return performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)
    }

    // =========================================================================
    // SPLIT
    // =========================================================================
    fun triggerSplitScreen(): Boolean {
        val fg = lastForegroundPkg
        if (fg == null || fg == packageName || fg == "android") {
            Toast.makeText(
                this,
                "Abre una app primero (Brave, Ajustes, YouTube). El split no funciona desde el escritorio.",
                Toast.LENGTH_LONG
            ).show()
            return false
        }
        if (performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)) return true
        return splitViaRecents()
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
            mainHandler.postDelayed(splitFallbackRunnable, 1200L)
        } catch (_: Exception) {
            clearPendingSplit()
            Toast.makeText(this, "No se pudo abrir la primera app", Toast.LENGTH_SHORT).show()
        }
    }

    private fun attemptSplitNow() {
        val intent2 = pendingSplitIntent2 ?: return
        clearPendingSplit()
        if (performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)) {
            mainHandler.postDelayed({ launchAdjacent(intent2) }, 300L)
        } else if (performGlobalAction(GLOBAL_ACTION_RECENTS)) {
            mainHandler.postDelayed({ automateSplitFromRecents(0, intent2) }, 800L)
        } else {
            toastSplitFail()
        }
    }

    private fun splitViaRecents(): Boolean {
        if (!performGlobalAction(GLOBAL_ACTION_RECENTS)) return false
        mainHandler.postDelayed({ automateSplitFromRecents(0, null) }, 800L)
        return true
    }

    /**
     * Dentro de Recientes: busca y pulsa "Pantalla dividida".
     * Si no está a la vista, abre el menú de la primera tarjeta y vuelve a buscar.
     */
    private fun automateSplitFromRecents(attempt: Int, intent2: Intent?) {
        val root = rootInActiveWindow
        if (root != null) {
            if (clickNodeContaining(root, SPLIT_KEYS)) {
                if (intent2 != null) mainHandler.postDelayed({ launchAdjacent(intent2) }, 700L)
                return
            }
            if (attempt == 0 && clickFirstAppIcon(root)) {
                mainHandler.postDelayed({ automateSplitFromRecents(1, intent2) }, 600L)
                return
            }
        }
        if (attempt < 3) {
            mainHandler.postDelayed({ automateSplitFromRecents(attempt + 1, intent2) }, 500L)
        } else {
            toastSplitFail()
        }
    }

    private fun launchAdjacent(intent2: Intent) {
        try {
            startActivity(intent2)
        } catch (_: Exception) {
            Toast.makeText(this, "Split activo, pero no se pudo abrir la app 2 al lado", Toast.LENGTH_SHORT).show()
        }
    }

    private fun toastSplitFail() {
        Toast.makeText(
            this,
            "No encontré 'Pantalla dividida' en Recientes. Prueba disparándolo DENTRO de una app abierta.",
            Toast.LENGTH_LONG
        ).show()
    }

    // =========================================================================
    // Utilidades de nodos
    // =========================================================================
    private fun clickNodeContaining(root: AccessibilityNodeInfo, keys: List<String>): Boolean {
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            val node = stack.removeLast()
            val text = node.text?.toString()?.lowercase().orEmpty()
            val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
            if (keys.any { text.contains(it) || desc.contains(it) }) {
                if (clickNodeOrParent(node)) return true
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { stack.addLast(it) }
            }
        }
        return false
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        while (current != null) {
            if (current.isClickable) {
                return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            }
            current = current.parent
        }
        return false
    }

    private fun clickFirstAppIcon(root: AccessibilityNodeInfo): Boolean {
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            val node = stack.removeLast()
            val cls = node.className?.toString().orEmpty()
            val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
            if (cls.contains("ImageView") && node.isClickable && desc.isNotEmpty() &&
                IGNORED_DESCS.none { desc.contains(it) }
            ) {
                if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
            }
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { stack.addLast(it) }
            }
        }
        return false
    }

    private fun clearPendingSplit() {
        mainHandler.removeCallbacks(splitFallbackRunnable)
        pendingSplitPkg1 = null
        pendingSplitIntent2 = null
    }

    companion object {
        private val SPLIT_KEYS = listOf("dividida", "dividir", "split")
        private val IGNORED_DESCS = listOf("cerrar", "close", "limpiar", "clear", "quitar", "remove")

        @Volatile
        var instance: ZeroLagAccessibilityService? = null
            private set

        fun isRunning(): Boolean = instance != null
    }
}
