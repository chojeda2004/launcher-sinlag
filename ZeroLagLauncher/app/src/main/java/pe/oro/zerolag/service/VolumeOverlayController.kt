package pe.oro.zerolag.service

import android.content.Context
import android.graphics.PixelFormat
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import pe.oro.zerolag.R
import pe.oro.zerolag.data.LauncherPrefs
import pe.oro.zerolag.util.SubZeroVolume

class VolumeOverlayController(
    private val context: Context,
    private val onRequestSplitScreen: () -> Unit
) {
    private val wm = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val prefs = LauncherPrefs(context)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var hudView: View? = null
    private var edgeView: View? = null
    private val autoHideRunnable = Runnable { hideVolumeHud() }

    fun showVolumeHud() {
        if (!Settings.canDrawOverlays(context)) return
        mainHandler.post {
            if (hudView == null) {
                val view = LayoutInflater.from(context).inflate(R.layout.overlay_volume_hud, null)
                setupHudListeners(view)
                val params = WindowManager.LayoutParams(
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.WRAP_CONTENT,
                    WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                    WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                        WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH,
                    PixelFormat.TRANSLUCENT
                ).apply {
                    gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                    y = (72 * context.resources.displayMetrics.density).toInt()
                }
                view.setOnTouchListener { _, event ->
                    if (event.action == MotionEvent.ACTION_OUTSIDE) { hideVolumeHud(); true }
                    else { scheduleAutoHide(); false }
                }
                try { wm.addView(view, params); hudView = view } catch (_: Exception) { return@post }
            }
            hudView?.let { refreshHudValues(it) }
            scheduleAutoHide()
        }
    }

    fun hideVolumeHud() {
        mainHandler.removeCallbacks(autoHideRunnable)
        mainHandler.post {
            hudView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
            hudView = null
        }
    }

    fun setEdgeHandleVisible(visible: Boolean) {
        mainHandler.post {
            if (!visible || !Settings.canDrawOverlays(context)) { removeEdgeHandle(); return@post }
            if (edgeView != null) return@post
            val density = context.resources.displayMetrics.density
            val handle = View(context).apply {
                setBackgroundResource(R.drawable.bg_edge_handle)
                setOnClickListener { showVolumeHud() }
                setOnLongClickListener { onRequestSplitScreen(); true }
            }
            val params = WindowManager.LayoutParams(
                (10 * density).toInt(), (76 * density).toInt(),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
                PixelFormat.TRANSLUCENT
            ).apply { gravity = Gravity.END or Gravity.CENTER_VERTICAL }
            try { wm.addView(handle, params); edgeView = handle } catch (_: Exception) {}
        }
    }

    fun hideAllForBanking() {
        hideVolumeHud()
        mainHandler.post { removeEdgeHandle() }
    }

    fun destroy() = hideAllForBanking()

    private fun removeEdgeHandle() {
        edgeView?.let { try { wm.removeView(it) } catch (_: Exception) {} }
        edgeView = null
    }

    private fun setupHudListeners(view: View) {
        val seek = view.findViewById<SeekBar>(R.id.seekHudMedia)
        seek.max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) { setMediaVolume(progress); refreshHudValues(view); scheduleAutoHide() }
            }
            override fun onStartTrackingTouch(sb: SeekBar?) = scheduleAutoHide()
            override fun onStopTrackingTouch(sb: SeekBar?) = scheduleAutoHide()
        })

        view.findViewById<View>(R.id.btnHudUltra).setOnClickListener {
            if (SubZeroVolume.isActive) {
                SubZeroVolume.disable()
                prefs.isUltraLowEnabled = false
            } else {
                val ok = SubZeroVolume.enable()
                prefs.isUltraLowEnabled = ok
                if (!ok) Toast.makeText(context, "Tu ROM bloquea el atenuador global", Toast.LENGTH_SHORT).show()
            }
            refreshHudValues(view)
            scheduleAutoHide()
        }
        view.findViewById<View>(R.id.btnHudZero).setOnClickListener {
            setMediaVolume(0); refreshHudValues(view); scheduleAutoHide()
        }
        view.findViewById<View>(R.id.btnHudMin).setOnClickListener {
            setMediaVolume(1); refreshHudValues(view); scheduleAutoHide()
        }
        view.findViewById<View>(R.id.btnHudMinus).setOnClickListener {
            stepMedia(-1); refreshHudValues(view); scheduleAutoHide()
        }
        view.findViewById<View>(R.id.btnHudPlus).setOnClickListener {
            stepMedia(+1); refreshHudValues(view); scheduleAutoHide()
        }
        view.findViewById<View>(R.id.btnHudSplit).setOnClickListener {
            hideVolumeHud()
            onRequestSplitScreen()
        }
    }

    private fun refreshHudValues(view: View) {
        val cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        view.findViewById<TextView>(R.id.tvHudValue).text = "Multimedia  $cur / $max"
        val seek = view.findViewById<SeekBar>(R.id.seekHudMedia)
        seek.max = max
        seek.progress = cur
        val ultra = view.findViewById<TextView>(R.id.btnHudUltra)
        ultra.text = if (SubZeroVolume.isActive) "Ultra ✓" else "Ultra"
        ultra.setTextColor(
            ContextCompat.getColor(
                context,
                if (SubZeroVolume.isActive) R.color.accent_cyan else R.color.text_secondary
            )
        )
    }

    private fun stepMedia(delta: Int) {
        val cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        setMediaVolume((cur + delta).coerceIn(0, max))
    }

    private fun setMediaVolume(level: Int) {
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, level.coerceIn(0, max), 0)
    }

    private fun scheduleAutoHide() {
        mainHandler.removeCallbacks(autoHideRunnable)
        mainHandler.postDelayed(autoHideRunnable, 3400L)
    }
}
