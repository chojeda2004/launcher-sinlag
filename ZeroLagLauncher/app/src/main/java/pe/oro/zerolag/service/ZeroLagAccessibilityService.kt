package pe.oro.zerolag.service

import android.accessibilityservice.AccessibilityService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Rect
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
    // SPLIT MANUAL (pestaña lateral)
    // =========================================================================
    fun triggerSplitScreen(): Boolean {
        val fg = lastForegroundPkg
        Log.i(TAG, "triggerSplit: fg=$fg")
        if (fg == null || fg == packageName || fg == "android") {
            toast("Abre una app primero (Brave, YouTube). El split no existe desde el escritorio.")
            return false
        }
        if (performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)) {
            Log.i(TAG, "triggerSplit: toggle OK")
            return true
        }
        Log.w(TAG, "triggerSplit: toggle rechazado -> Recientes")
        return splitViaRecents()
    }

    // =========================================================================
    // SPLIT AUTOMÁTICO con componente explícito (sin diálogo "abrir con…")
    // =========================================================================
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
            Log.i(TAG, "Etapa 1: abriendo $pkg1/$act1, espero primer plano")
            postStage({ waitForeground(0) }, 250L)
        } catch (e: Exception) {
            Log.e(TAG, "Etapa 1 falló", e)
            clearPendingSplit()
            toast("No se pudo abrir la primera app")
        }
    }

    /**
     * Componente explícito = cero ResolverActivity = cero diálogo "abrir con".
     * Si no tenemos la actividad guardada (pares viejos), cae al intent normal.
     */
    private fun launchIntentFor(pkg: String, act: String): Intent? {
        return if (act.isNotBlank()) {
            Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setComponent(ComponentName(pkg, act))
        } else {
            packageManager.getLaunchIntentForPackage(pkg)
        }
    }

    private fun waitForeground(attempt: Int) {
        val fg = lastForegroundPkg
        Log.i(TAG, "Etapa 1 chequeo #$attempt: fg=$fg (espero $pendingSplitPkg1)")
        when {
            fg == pendingSplitPkg1 -> postStage({ adjacentLaunch() }, 350L)
            attempt < 8 -> postStage({ waitForeground(attempt + 1) }, 250L)
            else -> adjacentLaunch()
        }
    }

    private fun adjacentLaunch() {
        val intent2 = pendingSplitIntent2 ?: return
        val before = countAppWindows()
        Log.i(TAG, "Etapa 2: lanzamiento adyacente directo (ventanas app antes: $before)")
        try {
            startActivity(intent2)
        } catch (e: Exception) {
            Log.e(TAG, "Etapa 2: startActivity falló", e)
        }
        postStage({ verifySplit(before, 0) }, 1200L)
    }

    private fun verifySplit(before: Int, attempt: Int) {
        val now = countAppWindows()
        Log.i(TAG, "Etapa 2 verificación #$attempt: ventanas app = $now (antes $before)")
        when {
            now > before -> {
                Log.i(TAG, "SPLIT OK por lanzamiento adyacente")
                clearPendingSplit()
                toast("Split listo ✓")
            }
            attempt < 2 -> postStage({ verifySplit(before, attempt + 1) }, 500L)
            else -> {
                Log.w(TAG, "Etapa 2: adyacente no dividió -> pruebo toggle")
                toggleThenRecents()
            }
        }
    }

    private fun toggleThenRecents() {
        if (performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)) {
            Log.i(TAG, "Etapa 3: toggle OK")
            postStage({ launchAdjacentFinal() }, 500L)
        } else {
            Log.w(TAG, "Etapa 3: toggle rechazado -> Recientes")
            val opened = performGlobalAction(GLOBAL_ACTION_RECENTS)
            Log.i(TAG, "Etapa 4: Recientes abierto: $opened")
            postStage({ automateSplitFromRecents(0) }, 900L)
        }
    }

    private fun launchAdjacentFinal() {
        val intent2 = pendingSplitIntent2 ?: return
        clearPendingSplit()
        try {
            startActivity(intent2)
        } catch (e: Exception) {
            Log.e(TAG, "Lanzamiento final falló", e)
        }
    }

    private fun splitViaRecents(): Boolean {
        if (!performGlobalAction(GLOBAL_ACTION_RECENTS)) return false
        postStage({ automateSplitFromRecents(0) }, 900L)
        return true
    }

    private fun automateSplitFromRecents(attempt: Int) {
        val root = rootInActiveWindow
        Log.i(TAG, "Recientes escaneo #$attempt: root=${root?.packageName}")
        if (attempt == 0 && root != null) dumpTree(root)
        if (root != null) {
            if (clickNodeContaining(root, SPLIT_KEYS)) {
                Log.i(TAG, "Recientes: botón split pulsado")
                postStage({ launchAdjacentFinal() }, 700L)
                return
            }
            if (attempt == 0) {
                val clicked = clickFirstCard(root)
                Log.i(TAG, "Recientes: clic en tarjeta: $clicked")
                if (clicked) {
                    postStage({ automateSplitFromRecents(1) }, 600L)
                    return
                }
            }
        }
        if (attempt < 4) {
            postStage({ automateSplitFromRecents(attempt + 1) }, 500L)
        } else {
            Log.e(TAG, "Recientes: sin botón de split")
            clearPendingSplit()
            toast("MiFavor no expone split en Recientes (ver logcat)")
        }
    }

    private fun countAppWindows(): Int {
        var n = 0
        for (w in windows) {
            if (w.type == AccessibilityWindowInfo.TYPE_APPLICATION) n++
        }
        return n
    }

    private fun dumpTree(root: AccessibilityNodeInfo) {
        val bounds = Rect()
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var count = 0
        while (stack.isNotEmpty() && count < 80) {
            val node = stack.removeLast()
            node.getBoundsInScreen(bounds)
            Log.i(
                TAG,
                "nodo: cls=${node.className} txt=${node.text} desc=${node.contentDescription} click=${node.isClickable} bounds=$bounds"
            )
            count++
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { stack.addLast(it) }
            }
        }
    }

    private fun clickFirstCard(root: AccessibilityNodeInfo): Boolean {
        val bounds = Rect()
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
            for (i in 0 until node.childCount) {
                node.getChild(i)?.let { stack.addLast(it) }
            }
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

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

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
    }

    companion object {
        private const val TAG = "ZeroLagSplit"
        private val SPLIT_KEYS = listOf("dividida", "dividir", "split", "ventana")
        private val IGNORED_DESCS = listOf("cerrar", "close", "limpiar", "clear", "quitar", "remove")

        @Volatile
        var instance: ZeroLagAccessibilityService? = null
            private set

        fun isRunning(): Boolean = instance != null
    }
}
