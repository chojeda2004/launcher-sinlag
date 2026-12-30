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

    // --- Estado del split por etapas ---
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
    // SPLIT MANUAL (pestaña lateral / botón): requiere app en primer plano
    // =========================================================================
    fun triggerSplitScreen(): Boolean {
        val fg = lastForegroundPkg
        Log.i(TAG, "triggerSplit: fg=$fg")
        if (fg == null || fg == packageName || fg == "android") {
            Toast.makeText(
                this,
                "Abre una app primero (Brave, YouTube). El split no existe desde el escritorio.",
                Toast.LENGTH_LONG
            ).show()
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
    // SPLIT AUTOMÁTICO (mantener presionada app en el home -> elegir app 2)
    // Etapa 1: abrir app 1 y ESPERAR a que reporte primer plano
    // Etapa 2: toggle con reintentos
    // Etapa 3: app 2 al lado  |  Respaldo: automatizar Recientes
    // =========================================================================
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
            Log.i(TAG, "Etapa 1: abriendo $pkg1, espero primer plano")
            postStage({ waitForeground(0) }, 250L)
        } catch (e: Exception) {
            Log.e(TAG, "Etapa 1 falló", e)
            clearPendingSplit()
            Toast.makeText(this, "No se pudo abrir la primera app", Toast.LENGTH_SHORT).show()
        }
    }

    private fun waitForeground(attempt: Int) {
        val fg = lastForegroundPkg
        Log.i(TAG, "Etapa 1 chequeo #$attempt: fg=$fg (espero $pendingSplitPkg1)")
        when {
            fg == pendingSplitPkg1 -> postStage({ toggleWithRetries(0) }, 300L)
            attempt < 8 -> postStage({ waitForeground(attempt + 1) }, 250L)
            else -> {
                Log.w(TAG, "Etapa 1: la app 1 no reportó primer plano; intento toggle igual")
                toggleWithRetries(0)
            }
        }
    }

    private fun toggleWithRetries(attempt: Int) {
        val ok = performGlobalAction(GLOBAL_ACTION_TOGGLE_SPLIT_SCREEN)
        Log.i(TAG, "Etapa 2 intento #$attempt: toggle=$ok (fg=${lastForegroundPkg})")
        when {
            ok -> postStage({ launchAdjacent() }, 500L)
            attempt < 2 -> postStage({ toggleWithRetries(attempt + 1) }, 400L)
            else -> {
                Log.w(TAG, "Etapa 2: MyOS rechazó el toggle -> automatizo Recientes")
                val opened = performGlobalAction(GLOBAL_ACTION_RECENTS)
                Log.i(TAG, "Recientes abierto: $opened")
                postStage({ automateSplitFromRecents(0) }, 900L)
            }
        }
    }

    private fun launchAdjacent() {
        val intent2 = pendingSplitIntent2
        if (intent2 == null) {
            Log.w(TAG, "Etapa 3: sin intent2, aborto")
            return
        }
        clearPendingSplit()
        try {
            startActivity(intent2)
            Log.i(TAG, "Etapa 3: app 2 lanzada al lado")
        } catch (e: Exception) {
            Log.e(TAG, "Etapa 3 falló", e)
            Toast.makeText(this, "Split activo, pero la app 2 no abrió al lado", Toast.LENGTH_SHORT).show()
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
        if (root != null) {
            if (clickNodeContaining(root, SPLIT_KEYS)) {
                Log.i(TAG, "Recientes: botón de split pulsado")
                postStage({ launchAdjacent() }, 700L)
                return
            }
            if (attempt == 0) {
                val clicked = clickFirstAppIcon(root)
                Log.i(TAG, "Recientes: menú de tarjeta pulsado: $clicked")
                if (clicked) {
                    postStage({ automateSplitFromRecents(1) }, 600L)
                    return
                }
            }
        }
        if (attempt < 4) {
            postStage({ automateSplitFromRecents(attempt + 1) }, 500L)
        } else {
            Log.e(TAG, "Recientes: no encontré el botón de split, me rindo")
            clearPendingSplit()
            Toast.makeText(
                this,
                "MyOS no mostró 'Pantalla dividida' en Recientes",
                Toast.LENGTH_LONG
            ).show()
        }
    }

    private fun postStage(r: Runnable, delay: Long) {
        stageRunnable?.let { mainHandler.removeCallbacks(it) }
        stageRunnable = r
        mainHandler.postDelayed(r, delay)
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
