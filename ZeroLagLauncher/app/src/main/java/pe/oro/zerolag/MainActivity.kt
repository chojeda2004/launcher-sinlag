package pe.oro.zerolag

import android.app.role.RoleManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.Editable
import android.text.TextWatcher
import android.view.GestureDetector
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import pe.oro.zerolag.data.IconCache
import pe.oro.zerolag.data.LauncherPrefs
import pe.oro.zerolag.model.AppEntry
import pe.oro.zerolag.model.SplitPair
import pe.oro.zerolag.service.ZeroLagAccessibilityService
import pe.oro.zerolag.ui.AppGridAdapter
import pe.oro.zerolag.util.AnimationTuner
import pe.oro.zerolag.util.SubZeroVolume
import pe.oro.zerolag.util.SystemOptimizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

class MainActivity : AppCompatActivity() {

    private enum class Screen { DESKTOP, DRAWER, CONTROL }

    private lateinit var prefs: LauncherPrefs
    private lateinit var iconCache: IconCache
    private lateinit var audioManager: AudioManager
    private lateinit var gestureDetector: GestureDetector
    private val bgExecutor = Executors.newFixedThreadPool(2)

    private var allApps: List<AppEntry> = emptyList()
    private var currentScreen: Screen = Screen.DESKTOP

    // Screens
    private lateinit var panelDesktop: View
    private lateinit var panelDrawer: View
    private lateinit var panelControl: View

    // Desktop views
    private lateinit var tvDateStatus: TextView
    private lateinit var rvDesktopGrid: RecyclerView
    private lateinit var dockContainer: LinearLayout
    private lateinit var desktopAdapter: AppGridAdapter

    // Drawer views
    private lateinit var etSearch: EditText
    private lateinit var rvAllApps: RecyclerView
    private lateinit var drawerAdapter: AppGridAdapter

    // Control Center views
    private lateinit var tvPermStatus: TextView
    private lateinit var switchCustomVolume: SwitchCompat
    private lateinit var switchEdgeHandle: SwitchCompat
    private lateinit var switchBankAutoHide: SwitchCompat
    private lateinit var btnPickApp1: TextView
    private lateinit var btnPickApp2: TextView
    private lateinit var containerSavedPairs: LinearLayout
    private lateinit var containerVolumeChannels: LinearLayout
    private lateinit var tvRamStats: TextView
    private lateinit var progressRam: ProgressBar
    private var tvFluidezStatus: TextView? = null

    private var selectedSplitApp1: AppEntry? = null
    private var selectedSplitApp2: AppEntry? = null

    // Diálogo oficial del sistema para elegir launcher predeterminado (Android 10+)
    private val roleLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { refreshPermissionStatus() }

    private data class VolumeRowRef(
        val streamType: Int,
        val tvValue: TextView,
        val seekBar: SeekBar
    )
    private val volumeRows = mutableListOf<VolumeRowRef>()

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_PACKAGE_ADDED,
                Intent.ACTION_PACKAGE_REMOVED,
                Intent.ACTION_PACKAGE_CHANGED -> loadInstalledAppsAsync()
                "android.media.VOLUME_CHANGED_ACTION" -> refreshVolumeControls()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        prefs = LauncherPrefs(this)
        iconCache = IconCache(this)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager

        bindViews()
        setupGestures()
        setupDesktopAndDrawer()
        setupControlCenter()
        registerReceivers()

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (currentScreen != Screen.DESKTOP) {
                    showScreen(Screen.DESKTOP)
                }
            }
        })

        loadInstalledAppsAsync()
        refreshDesktopStatus()
    }

    override fun onResume() {
        super.onResume()
        refreshDesktopStatus()
        refreshPermissionStatus()
        refreshVolumeControls()
        ZeroLagAccessibilityService.instance?.syncOverlayPreferences()
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            unregisterReceiver(systemReceiver)
        } catch (_: Exception) {
        }
        bgExecutor.shutdownNow()
    }

    override fun dispatchTouchEvent(ev: MotionEvent?): Boolean {
        if (currentScreen == Screen.DESKTOP && ev != null) {
            gestureDetector.onTouchEvent(ev)
        }
        return super.dispatchTouchEvent(ev)
    }

    private fun bindViews() {
        panelDesktop = findViewById(R.id.panelDesktop)
        panelDrawer = findViewById(R.id.panelDrawer)
        panelControl = findViewById(R.id.panelControl)

        tvDateStatus = findViewById(R.id.tvDateStatus)
        rvDesktopGrid = findViewById(R.id.rvDesktopGrid)
        dockContainer = findViewById(R.id.dockContainer)

        etSearch = findViewById(R.id.etSearch)
        rvAllApps = findViewById(R.id.rvAllApps)

        tvPermStatus = findViewById(R.id.tvPermStatus)
        switchCustomVolume = findViewById(R.id.switchCustomVolume)
        switchEdgeHandle = findViewById(R.id.switchEdgeHandle)
        switchBankAutoHide = findViewById(R.id.switchBankAutoHide)
        btnPickApp1 = findViewById(R.id.btnPickApp1)
        btnPickApp2 = findViewById(R.id.btnPickApp2)
        containerSavedPairs = findViewById(R.id.containerSavedPairs)
        containerVolumeChannels = findViewById(R.id.containerVolumeChannels)
        tvRamStats = findViewById(R.id.tvRamStats)
        progressRam = findViewById(R.id.progressRam)
    }

    private fun setupGestures() {
        gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                if (e1 == null) return false
                val dy = e2.y - e1.y
                val dx = e2.x - e1.x
                if (abs(dy) > abs(dx) && abs(dy) > 120 && abs(velocityY) > 200) {
                    if (dy < 0) {
                        showScreen(Screen.DRAWER)
                        return true
                    } else {
                        ZeroLagAccessibilityService.instance?.expandNotifications()
                        return true
                    }
                }
                return false
            }
        })
    }

    private fun showScreen(screen: Screen) {
        currentScreen = screen
        panelDesktop.visibility = if (screen == Screen.DESKTOP) View.VISIBLE else View.GONE
        panelDrawer.visibility = if (screen == Screen.DRAWER) View.VISIBLE else View.GONE
        panelControl.visibility = if (screen == Screen.CONTROL) View.VISIBLE else View.GONE

        when (screen) {
            Screen.DESKTOP -> refreshDesktopStatus()
            Screen.CONTROL -> {
                refreshPermissionStatus()
                refreshVolumeControls()
                refreshRamStats()
                renderSavedPairs()
                updateFluidezStatus()
            }
            Screen.DRAWER -> Unit
        }
    }

    private fun setupDesktopAndDrawer() {
        findViewById<View>(R.id.btnOpenControlCenter).setOnClickListener { showScreen(Screen.CONTROL) }
        findViewById<View>(R.id.btnCloseControl).setOnClickListener { showScreen(Screen.DESKTOP) }
        findViewById<View>(R.id.btnCloseDrawer).setOnClickListener { showScreen(Screen.DESKTOP) }
        findViewById<View>(R.id.tvSwipeHint).setOnClickListener { showScreen(Screen.DRAWER) }

        findViewById<View>(R.id.btnQuickVolHud).setOnClickListener {
            val svc = ZeroLagAccessibilityService.instance
            if (svc != null && Settings.canDrawOverlays(this)) {
                svc.showVolumeOverlayNow()
            } else {
                showScreen(Screen.CONTROL)
                Toast.makeText(this, "Activa Superposición y Accesibilidad para usar la barra flotante", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<View>(R.id.btnQuickSplit).setOnClickListener {
            val svc = ZeroLagAccessibilityService.instance
            if (svc != null) {
                svc.triggerSplitScreen()
            } else {
                showScreen(Screen.CONTROL)
                Toast.makeText(this, "Activa Accesibilidad en Control Total para dividir con 1 toque", Toast.LENGTH_SHORT).show()
            }
        }

        // Antes "Limpiar RAM" (placebo). Ahora: fluidez real del sistema.
        findViewById<TextView>(R.id.btnQuickRamBoost).apply {
            text = "Fluidez 0.5x"
            setOnClickListener { applyFluidez(0.5f) }
        }

        desktopAdapter = AppGridAdapter(
            pm = packageManager,
            iconCache = iconCache,
            executor = bgExecutor,
            onClick = { launchApp(it.packageName) },
            onLongClick = { showAppOptionsDialog(it) }
        )
        rvDesktopGrid.layoutManager = GridLayoutManager(this, 4)
        rvDesktopGrid.setHasFixedSize(true)
        rvDesktopGrid.adapter = desktopAdapter

        drawerAdapter = AppGridAdapter(
            pm = packageManager,
            iconCache = iconCache,
            executor = bgExecutor,
            onClick = {
                launchApp(it.packageName)
                showScreen(Screen.DESKTOP)
            },
            onLongClick = { showAppOptionsDialog(it) }
        )
        rvAllApps.layoutManager = GridLayoutManager(this, 4)
        rvAllApps.setHasFixedSize(true)
        rvAllApps.setItemViewCacheSize(28)
        rvAllApps.adapter = drawerAdapter

        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                filterApps(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) = Unit
        })
    }

    private fun loadInstalledAppsAsync() {
        bgExecutor.execute {
            val mainIntent = Intent(Intent.ACTION_MAIN, null).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
            }
            val resolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageManager.queryIntentActivities(
                    mainIntent,
                    android.content.pm.PackageManager.ResolveInfoFlags.of(0L)
                )
            } else {
                @Suppress("DEPRECATION")
                packageManager.queryIntentActivities(mainIntent, 0)
            }

            val favSet = prefs.getFavorites()
            val myPkg = packageName
            val list = resolved
                .filter { it.activityInfo.packageName != myPkg }
                .map { info ->
                    val pkg = info.activityInfo.packageName
                    AppEntry(
                        label = info.loadLabel(packageManager).toString(),
                        packageName = pkg,
                        activityName = info.activityInfo.name,
                        isFavorite = favSet.contains(pkg)
                    )
                }
                .distinctBy { it.packageName }
                .sortedBy { it.label.lowercase(Locale.getDefault()) }

            runOnUiThread {
                allApps = list
                updateDesktopAndDrawer()
            }
        }
    }

    private fun updateDesktopAndDrawer() {
        val favs = allApps.filter { it.isFavorite }
        val desktopApps = if (favs.isNotEmpty()) favs else allApps.take(12)
        desktopAdapter.submitList(desktopApps)
        filterApps(etSearch.text?.toString().orEmpty())
        renderDock(desktopApps.take(4))
    }

    private fun renderDock(dockApps: List<AppEntry>) {
        dockContainer.removeAllViews()
        val density = resources.displayMetrics.density
        val iconSize = (40 * density).toInt()

        fun addDockApp(app: AppEntry) {
            val iv = ImageView(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, iconSize, 1f).apply {
                    gravity = Gravity.CENTER
                }
                scaleType = ImageView.ScaleType.FIT_CENTER
                setOnClickListener { launchApp(app.packageName) }
                setOnLongClickListener {
                    showAppOptionsDialog(app)
                    true
                }
            }
            val cached = iconCache.get(app.packageName)
            if (cached != null) {
                iv.setImageBitmap(cached)
            } else {
                bgExecutor.execute {
                    val bmp = iconCache.loadAndCache(packageManager, app.packageName)
                    if (bmp != null) runOnUiThread { iv.setImageBitmap(bmp) }
                }
            }
            dockContainer.addView(iv)
        }

        val left = dockApps.take(2)
        val right = dockApps.drop(2).take(2)

        left.forEach { addDockApp(it) }

        val appsBtn = TextView(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, (44 * density).toInt(), 1f).apply {
                gravity = Gravity.CENTER
            }
            gravity = Gravity.CENTER
            text = "::: "
            textSize = 18f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.accent_cyan))
            setBackgroundResource(R.drawable.bg_chip_accent)
            setOnClickListener { showScreen(Screen.DRAWER) }
        }
        dockContainer.addView(appsBtn)

        right.forEach { addDockApp(it) }
    }

    private fun filterApps(query: String) {
        val q = query.trim().lowercase(Locale.getDefault())
        val filtered = if (q.isEmpty()) allApps else allApps.filter {
            it.label.lowercase(Locale.getDefault()).contains(q)
        }
        drawerAdapter.submitList(filtered)
    }

    private fun launchApp(packageName: String) {
        val intent = packageManager.getLaunchIntentForPackage(packageName) ?: return
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            startActivity(intent)
        } catch (_: Exception) {
            Toast.makeText(this, "No se pudo abrir la app", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showAppOptionsDialog(app: AppEntry) {
        val favLabel = if (app.isFavorite) "Quitar del Escritorio" else "Fijar en el Escritorio"
        val options = arrayOf(
            favLabel,
            "Info de App (Forzar detención / Caché)",
            "Desinstalar"
        )
        AlertDialog.Builder(this)
            .setTitle(app.label)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        val added = prefs.toggleFavorite(app.packageName)
                        allApps = allApps.map {
                            if (it.packageName == app.packageName) it.copy(isFavorite = added) else it
                        }
                        updateDesktopAndDrawer()
                    }
                    1 -> {
                        startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.parse("package:${app.packageName}")
                        })
                    }
                    2 -> {
                        startActivity(Intent(Intent.ACTION_DELETE).apply {
                            data = Uri.parse("package:${app.packageName}")
                        })
                    }
                }
            }
            .show()
    }

    // =========================================================================
    // CENTRO DE CONTROL
    // =========================================================================
    private fun setupControlCenter() {
        findViewById<View>(R.id.btnGrantOverlay).setOnClickListener {
            val intent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$packageName")
            )
            startActivity(intent)
        }

        findViewById<View>(R.id.btnGrantAccessibility).setOnClickListener {
            Toast.makeText(
                this,
                "Si el interruptor sale gris: Apps > ZeroLag > menú ⋮ > Permitir ajustes restringidos",
                Toast.LENGTH_LONG
            ).show()
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }

        switchCustomVolume.isChecked = prefs.isCustomVolumeEnabled
        switchCustomVolume.setOnCheckedChangeListener { _, checked ->
            prefs.isCustomVolumeEnabled = checked
        }

        switchEdgeHandle.isChecked = prefs.isEdgeHandleEnabled
        switchEdgeHandle.setOnCheckedChangeListener { _, checked ->
            prefs.isEdgeHandleEnabled = checked
            ZeroLagAccessibilityService.instance?.syncOverlayPreferences()
        }

        switchBankAutoHide.isChecked = prefs.isBankAutoHideEnabled
        switchBankAutoHide.setOnCheckedChangeListener { _, checked ->
            prefs.isBankAutoHideEnabled = checked
        }

        btnPickApp1.setOnClickListener {
            showAppPickerDialog("Elegir App 1") { app ->
                selectedSplitApp1 = app
                btnPickApp1.text = "App 1: ${app.label}"
            }
        }
        btnPickApp2.setOnClickListener {
            showAppPickerDialog("Elegir App 2") { app ->
                selectedSplitApp2 = app
                btnPickApp2.text = "App 2: ${app.label}"
            }
        }
        findViewById<View>(R.id.btnLaunchSplitPair).setOnClickListener {
            val a1 = selectedSplitApp1
            val a2 = selectedSplitApp2
            if (a1 == null || a2 == null) {
                Toast.makeText(this, "Elige 2 apps primero", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            launchPairInSplit(a1.packageName, a2.packageName)
        }
        findViewById<View>(R.id.btnSaveSplitPair).setOnClickListener {
            val a1 = selectedSplitApp1
            val a2 = selectedSplitApp2
            if (a1 == null || a2 == null) {
                Toast.makeText(this, "Elige 2 apps para guardar", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            prefs.saveSplitPair(
                SplitPair("${a1.packageName}_${a2.packageName}", a1.packageName, a1.label, a2.packageName, a2.label)
            )
            renderSavedPairs()
            Toast.makeText(this, "Par guardado", Toast.LENGTH_SHORT).show()
        }

        setupVolumeChannels()
        setupUltraLowRow()

        // Antes "OPTIMIZAR MEMORIA AHORA" (placebo). Ahora: fluidez real.
        findViewById<TextView>(R.id.btnRunBoost).apply {
            text = "ACTIVAR FLUIDEZ 0.5x"
            setOnClickListener { applyFluidez(0.5f) }
        }
        setupFluidezSection()

        findViewById<View>(R.id.btnOpenDevOptions).setOnClickListener {
            openDevOptions()
        }
        findViewById<View>(R.id.btnSetDefaultHome).setOnClickListener {
            requestDefaultHome()
        }
    }

    // ---- Launcher predeterminado con diálogo oficial (RoleManager) ----
    private fun requestDefaultHome() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val rm = getSystemService(RoleManager::class.java)
            if (rm != null && rm.isRoleAvailable(RoleManager.ROLE_HOME)) {
                if (rm.isRoleHeld(RoleManager.ROLE_HOME)) {
                    Toast.makeText(this, "ZeroLag ya es tu launcher predeterminado ✓", Toast.LENGTH_SHORT).show()
                    return
                }
                roleLauncher.launch(rm.createRequestRoleIntent(RoleManager.ROLE_HOME))
                return
            }
        }
        try {
            startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
        } catch (_: Exception) {
            startActivity(Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_HOME)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            })
        }
    }

    private fun isDefaultHome(): Boolean {
        val homeIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        @Suppress("DEPRECATION")
        val resolved = packageManager.resolveActivity(homeIntent, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
        return resolved?.activityInfo?.packageName == packageName
    }

    // ---- Fluidez del sistema (animaciones 0x / 0.5x / 1x) ----
    private fun setupFluidezSection() {
        val card = findViewById<View>(R.id.btnRunBoost).parent as? LinearLayout ?: return
        val insertIndex = card.indexOfChild(findViewById(R.id.btnRunBoost)) + 1

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(8) }
        }
        row.addView(makeFluidezChip("0x Instantáneo", 0f, 0))
        row.addView(makeFluidezChip("0.5x Rápido", 0.5f, dp(8)))
        row.addView(makeFluidezChip("1x Normal", 1f, dp(8)))
        card.addView(row, insertIndex)

        val status = TextView(this).apply {
            textSize = 11f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(6) }
        }
        card.addView(status, insertIndex + 1)
        tvFluidezStatus = status
        updateFluidezStatus()
    }

    private fun makeFluidezChip(label: String, scale: Float, marginStart: Int): TextView {
        return TextView(this).apply {
            text = label
            textSize = 12f
            gravity = Gravity.CENTER
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
            setBackgroundResource(R.drawable.bg_chip)
            setPadding(dp(8), dp(10), dp(8), dp(10))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                this.marginStart = marginStart
            }
            setOnClickListener { applyFluidez(scale) }
        }
    }

    private fun applyFluidez(scale: Float) {
        if (AnimationTuner.applyScale(this, scale)) {
            Toast.makeText(this, "Animaciones del sistema a ${scale}x ✓ Efecto inmediato", Toast.LENGTH_SHORT).show()
            updateFluidezStatus()
        } else {
            Toast.makeText(
                this,
                "Falta el permiso ADB (1 sola vez desde PC):\n${AnimationTuner.ADB_GRANT_COMMAND}\nMientras tanto, hazlo manual en Opciones de Desarrollador",
                Toast.LENGTH_LONG
            ).show()
            openDevOptions()
        }
    }

    private fun updateFluidezStatus() {
        val scale = AnimationTuner.currentScale(this)
        tvFluidezStatus?.text = "Animaciones del sistema: ${scale}x · Si los botones fallan, concede 1 vez por ADB: ${AnimationTuner.ADB_GRANT_COMMAND}"
    }

    private fun openDevOptions() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
        } catch (_: Exception) {
            startActivity(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))
        }
    }

    // ---- Volumen ultra-bajo (más bajo que el mínimo del sistema) ----
    private fun setupUltraLowRow() {
        val switch = SwitchCompat(this).apply {
            text = "Ultra-bajo: bajar MÁS que el mínimo del sistema"
            textSize = 13f
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
            setPadding(0, dp(4), 0, dp(10))
            isChecked = SubZeroVolume.isActive
        }
        val listener = object : CompoundButton.OnCheckedChangeListener {
            override fun onCheckedChanged(btn: CompoundButton, checked: Boolean) {
                if (checked) {
                    val ok = SubZeroVolume.enable()
                    prefs.isUltraLowEnabled = ok
                    if (!ok) {
                        btn.setOnCheckedChangeListener(null)
                        btn.isChecked = false
                        btn.setOnCheckedChangeListener(this)
                        Toast.makeText(this@MainActivity, "Tu ROM bloquea el atenuador global de audio", Toast.LENGTH_LONG).show()
                    } else {
                        Toast.makeText(this@MainActivity, "Ultra-bajo ACTIVO: con volumen en 1 sonará mucho más bajo", Toast.LENGTH_LONG).show()
                    }
                } else {
                    SubZeroVolume.disable()
                    prefs.isUltraLowEnabled = false
                }
            }
        }
        switch.setOnCheckedChangeListener(listener)
        containerVolumeChannels.addView(switch, 0)
    }

    private fun launchPairInSplit(pkg1: String, pkg2: String) {
        val svc = ZeroLagAccessibilityService.instance
        if (svc != null) {
            svc.launchSplitPairAutomatic(pkg1, pkg2)
        } else {
            Toast.makeText(this, "Activa el permiso 2 (Accesibilidad) para dividir en 1 toque", Toast.LENGTH_LONG).show()
        }
    }

    private fun showAppPickerDialog(title: String, onPicked: (AppEntry) -> Unit) {
        if (allApps.isEmpty()) return
        val names = allApps.map { it.label }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(names) { _, which -> onPicked(allApps[which]) }
            .show()
    }

    private fun renderSavedPairs() {
        containerSavedPairs.removeAllViews()
        val pairs = prefs.getSplitPairs()
        for (pair in pairs) {
            val tv = TextView(this).apply {
                text = "${pair.app1Label}  +  ${pair.app2Label}"
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
                textSize = 13f
                setBackgroundResource(R.drawable.bg_chip)
                setPadding(28, 24, 28, 24)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = 14 }
                setOnClickListener { launchPairInSplit(pair.app1Pkg, pair.app2Pkg) }
                setOnLongClickListener {
                    prefs.removeSplitPair(pair.id)
                    renderSavedPairs()
                    true
                }
            }
            containerSavedPairs.addView(tv)
        }
    }

    private fun setupVolumeChannels() {
        val channels = listOf(
            AudioManager.STREAM_MUSIC to "Multimedia",
            AudioManager.STREAM_RING to "Llamadas",
            AudioManager.STREAM_ALARM to "Alarmas",
            AudioManager.STREAM_NOTIFICATION to "Notificaciones"
        )
        val inflater = LayoutInflater.from(this)
        containerVolumeChannels.removeAllViews()
        volumeRows.clear()

        for ((stream, title) in channels) {
            val row = inflater.inflate(R.layout.item_volume_channel, containerVolumeChannels, false)
            row.findViewById<TextView>(R.id.tvChannelTitle).text = title
            val tvVal = row.findViewById<TextView>(R.id.tvChannelValue)
            val seek = row.findViewById<SeekBar>(R.id.seekChannel)
            seek.max = audioManager.getStreamMaxVolume(stream)

            seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        setVolumeSafe(stream, progress)
                        refreshVolumeControls()
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: SeekBar?) = Unit
            })

            row.findViewById<View>(R.id.btnChZero).setOnClickListener {
                setVolumeSafe(stream, 0)
                refreshVolumeControls()
            }
            row.findViewById<View>(R.id.btnChMin).setOnClickListener {
                setVolumeSafe(stream, 1)
                refreshVolumeControls()
            }
            row.findViewById<View>(R.id.btnChMinus).setOnClickListener {
                setVolumeSafe(stream, audioManager.getStreamVolume(stream) - 1)
                refreshVolumeControls()
            }
            row.findViewById<View>(R.id.btnChPlus).setOnClickListener {
                setVolumeSafe(stream, audioManager.getStreamVolume(stream) + 1)
                refreshVolumeControls()
            }

            volumeRows.add(VolumeRowRef(stream, tvVal, seek))
            containerVolumeChannels.addView(row)
        }
    }

    private fun setVolumeSafe(stream: Int, level: Int) {
        try {
            val max = audioManager.getStreamMaxVolume(stream)
            audioManager.setStreamVolume(stream, level.coerceIn(0, max), 0)
        } catch (_: SecurityException) {
            Toast.makeText(this, "No Molestar restringe este canal", Toast.LENGTH_SHORT).show()
        }
    }

    private fun refreshVolumeControls() {
        for (row in volumeRows) {
            val cur = audioManager.getStreamVolume(row.streamType)
            val max = audioManager.getStreamMaxVolume(row.streamType).coerceAtLeast(1)
            val pct = (cur * 100) / max
            row.seekBar.max = max
            row.seekBar.progress = cur
            row.tvValue.text = "$cur / $max ($pct%)"
        }
    }

    private fun refreshPermissionStatus() {
        val overlayOk = Settings.canDrawOverlays(this)
        val accOk = ZeroLagAccessibilityService.isRunning()
        val homeOk = isDefaultHome()
        tvPermStatus.text = buildString {
            appendLine(if (homeOk) "✓ Launcher predeterminado: ACTIVO" else "✗ Launcher predeterminado: Pendiente (botón verde abajo)")
            appendLine(if (overlayOk) "✓ Superposición (Barra de volumen flotante): ACTIVA" else "✗ Superposición: Pendiente (toca botón 1)")
            append(if (accOk) "✓ Accesibilidad (Dividir 1-toque + Teclas volumen): ACTIVA" else "✗ Accesibilidad: Pendiente (toca botón 2)")
        }
    }

    private fun refreshRamStats() {
        val snap = SystemOptimizer.getRamSnapshot(this)
        tvRamStats.text = "RAM libre: ${snap.availableMb} MB / ${snap.totalMb} MB (${snap.usedPercent}% usada)"
        progressRam.progress = snap.usedPercent
    }

    private fun refreshDesktopStatus() {
        val dateText = SimpleDateFormat("EEE d MMM", Locale("es", "PE"))
            .format(Date())
            .replaceFirstChar { it.uppercase() }
        val snap = SystemOptimizer.getRamSnapshot(this)
        val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val bat = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val batStr = if (bat in 0..100) " · Bat $bat%" else ""
        tvDateStatus.text = "$dateText · RAM ${snap.availableMb} MB$batStr"
    }

    private fun registerReceivers() {
        val pkgFilter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        ContextCompat.registerReceiver(this, systemReceiver, pkgFilter, ContextCompat.RECEIVER_EXPORTED)

        val volFilter = IntentFilter("android.media.VOLUME_CHANGED_ACTION")
        ContextCompat.registerReceiver(this, systemReceiver, volFilter, ContextCompat.RECEIVER_EXPORTED)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
