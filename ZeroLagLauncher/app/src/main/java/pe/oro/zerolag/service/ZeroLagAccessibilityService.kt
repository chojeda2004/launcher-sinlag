package pe.oro.zerolag.service

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.content.Intent
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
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

    private var pendingSplitPkg1: String? = null
    private var pendingSplitIntent2: Intent? = null
    private var stageRunnable: Runnable? = null

    // Detección de DoubleApp de ZTE: si aparece, esperamos selección y re-lanzamos app 2
    @Volatile
    private var doubleAppDetected = false

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        prefs = LauncherPrefs(this)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        overlayController = VolumeOverlayController(this) { triggerSplitScreen() }
        if (prefs.isUltraLowEnabled) SubZeroVolume.enable()
        syncOverlayPreferences()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        val cls = event.className?.toString().orEmpty()
        lastForegroundPkg = pkg

        // Detección del DoubleAppResolverActivity de ZTE
        if (pkg == DOUBLE_APP_PKG && cls.contains("DoubleAppResolverActivity")) {
            if (!doubleAppDetected && pendingSplitIntent2 != null) {
                Log.i(TAG, "DoubleApp de ZTE detectado: esperando selección del usuario")
                doubleAppDetected = true
            }
        } else if (doubleAppDetected && pkg != DOUBLE_APP_PKG && pkg != "com.android.systemui"
            && pkg != packageName && pkg != "android"
        ) {
            // El usuario seleccionó una versión y se abrió una app real
            Log.i(TAG, "Selección completada en DoubleApp, re-lanzando app 2 con split")
            doubleAppDetected = false
            val intent2 = pendingSplitIntent2
            if (intent2 != null) {
                pendingSplitIntent2 = null
                pendingSplitPkg1 = null
                mainHandler.postDelayed({
                    try {
                        intent2.addFlags(
                            Intent.FLAG_ACTIVITY_NEW_TASK or
                                Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or
                                Intent.FLAG_ACTIVITY_MULTIPLE_TASK
                        )
                        startActivity(intent2)
                        toast("Segunda app lanzada al lado ✓")
                    } catch (e: Exception) {
                        Log.e(TAG, "Re-lanzamiento de app 2 falló", e)
                    }
                }, 600L)
            }
        }

        if (pkg == pendingSplitPkg1 && !doubleAppDetected) {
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
        ) return super.onKeyEvent(event)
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

    fun showVolumeOverlayNow() { overlayController?.showVolumeHud() }
    fun expandNotifications(): Boolean = performGlobalAction(GLOBAL_ACTION_NOTIFICATIONS)

    fun triggerSplitScreen(): Boolean {
        val fg = lastForegroundPkg
        if (fg == null || fg == packageName || fg == "android") {
            toast("Abre una app primero")
            return false
        }
        if (performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)) return true
        return splitViaRecents()
    }

    fun launchSplitPairAutomatic(pkg1: String, act1: String, pkg2: String, act2: String) {
        val intent1 = launchIntentFor(pkg1, act1) ?: return
        val intent2 = launchIntentFor(pkg2, act2) ?: return
        intent1.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        intent2.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_MULTIPLE_TASK or
                Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT
        )
        try {
            clearPendingSplit()
            pendingSplitPkg1 = pkg1
            pendingSplitIntent2 = intent2
            startActivity(intent1)
            Log.i(TAG, "Etapa 1: abriendo $pkg1/$act1")
            postStage({ waitForeground(0) }, 250L)
        } catch (e: Exception) {
            Log.e(TAG, "Etapa 1 falló", e)
            clearPendingSplit()
            toast("No se pudo abrir la primera app")
        }
    }

    private fun launchIntentFor(pkg: String, act: String): Intent? {
        return if (act.isNotBlank()) {
            Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(android.content.ComponentName(pkg, act))
        } else {
            packageManager.getLaunchIntentForPackage(pkg)
        }
    }

    private fun waitForeground(attempt: Int) {
        val fg = lastForegroundPkg
        Log.i(TAG, "Etapa 1 chequeo #$attempt: fg=$fg (espero $pendingSplitPkg1)")
        when {
            fg == DOUBLE_APP_PKG -> {
                // ZTE interceptó: esperar selección (manejado en onAccessibilityEvent)
                Log.i(TAG, "DoubleApp activo, esperando selección del usuario")
            }
            fg == pendingSplitPkg1 -> {
                if (!doubleAppDetected) postStage({ adjacentLaunch() }, 350L)
            }
            attempt < 10 -> postStage({ waitForeground(attempt + 1) }, 250L)
            else -> adjacentLaunch()
        }
    }

    private fun adjacentLaunch() {
        val intent2 = pendingSplitIntent2 ?: return
        val before = countAppWindows()
        Log.i(TAG, "Etapa 2: lanzamiento adyacente (ventanas antes: $before)")
        try { startActivity(intent2) } catch (e: Exception) { Log.e(TAG, "Etapa 2 falló", e) }
        postStage({ verifySplit(before, 0) }, 1200L)
    }

    private fun verifySplit(before: Int, attempt: Int) {
        val now = countAppWindows()
        Log.i(TAG, "Etapa 2 verificación #$attempt: ventanas = $now (antes $before)")
        when {
            now > before -> {
                Log.i(TAG, "SPLIT OK")
                clearPendingSplit()
                toast("Split listo ✓")
            }
            attempt < 2 -> postStage({ verifySplit(before, attempt + 1) }, 500L)
            else -> {
                Log.w(TAG, "Adyacente no dividió -> toggle")
                toggleThenRecents()
            }
        }
    }

    private fun toggleThenRecents() {
        if (performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)) {
            postStage({ launchAdjacentFinal() }, 500L)
        } else {
            val opened = performGlobalAction(GLOBAL_ACTION_RECENTS)
            postStage({ automateSplitFromRecents(0) }, 900L)
        }
    }

    private fun launchAdjacentFinal() {
        val intent2 = pendingSplitIntent2 ?: return
        clearPendingSplit()
        try { startActivity(intent2) } catch (_: Exception) {}
    }

    private fun splitViaRecents(): Boolean {
        if (!performGlobalAction(GLOBAL_ACTION_RECENTS)) return false
        postStage({ automateSplitFromRecents(0) }, 900L)
        return true
    }

    private fun automateSplitFromRecents(attempt: Int) {
        val root = rootInActiveWindow
        if (attempt == 0 && root != null) dumpTree(root)
        if (root != null) {
            if (clickNodeContaining(root, SPLIT_KEYS)) {
                postStage({ launchAdjacentFinal() }, 700L)
                return
            }
            if (attempt == 0 && clickFirstCard(root)) {
                postStage({ automateSplitFromRecents(1) }, 600L)
                return
            }
        }
        if (attempt < 4) postStage({ automateSplitFromRecents(attempt + 1) }, 500L)
        else {
            clearPendingSplit()
            toast("No encontré 'Pantalla dividida' en Recientes")
        }
    }

    private fun countAppWindows(): Int {
        var n = 0
        for (w in windows) if (w.type == AccessibilityWindowInfo.TYPE_APPLICATION) n++
        return n
    }

    private fun dumpTree(root: AccessibilityNodeInfo) {
        val bounds = android.graphics.Rect()
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var count = 0
        while (stack.isNotEmpty() && count < 80) {
            val node = stack.removeLast()
            node.getBoundsInScreen(bounds)
            Log.i(TAG, "nodo: cls=${node.className} txt=${node.text} desc=${node.contentDescription} click=${node.isClickable} bounds=$bounds")
            count++
            for (i in 0 until node.childCount) node.getChild(i)?.let { stack.addLast(it) }
        }
    }

    private fun clickFirstCard(root: AccessibilityNodeInfo): Boolean {
        val bounds = android.graphics.Rect()
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            val node = stack.removeLast()
            if (node.isClickable) {
                node.getBoundsInScreen(bounds)
                val desc = node.contentDescription?.toString()?.lowercase().orEmpty()
                if (bounds.height() >= 250 && bounds.width() >= 150 &&
                    IGNORED_DESCS.none { desc.contains(it) }
                ) {
                    if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return true
                }
            }
            for (i in 0 until node.childCount) node.getChild(i)?.let { stack.addLast(it) }
        }
        return false
    }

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
            for (i in 0 until node.childCount) node.getChild(i)?.let { stack.addLast(it) }
        }
        return false
    }

    private fun clickNodeOrParent(node: AccessibilityNodeInfo): Boolean {
        var current: AccessibilityNodeInfo? = node
        while (current != null) {
            if (current.isClickable) return current.performAction(AccessibilityNodeInfo.ACTION_CLICK)
            current = current.parent
        }
        return false
    }

    private fun toast(msg: String) { Toast.makeText(this, msg, Toast.LENGTH_LONG).show() }

    private fun postStage(r: Runnable, delay: Long) {
        stageRunnable?.let { mainHandler.removeCallbacks(it) }
        stageRunnable = r
        mainHandler.postDelayed(r, delay)
    }

    private fun clearPendingSplit() {
        stageRunnable?.let { mainHandler.removeCallbacks(it) }
        stageRunnable = null
        pendingSplitPkg1 = null
        pendingSplitIntent2 = null
        doubleAppDetected = false
    }

    companion object {
        private const val TAG = "ZeroLagSplit"
        private const val DOUBLE_APP_PKG = "com.zte.cn.doubleapp"
        private val SPLIT_KEYS = listOf("dividida", "dividir", "split", "ventana")
        private val IGNORED_DESCS = listOf("cerrar", "close", "limpiar", "clear", "quitar", "remove")

        @Volatile
        var instance: ZeroLagAccessibilityService? = null
            private set

        fun isRunning(): Boolean = instance != null
    }
}
