package pe.oro.zerolag

import android.content.BroadcastReceiver
import android.content.ComponentName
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
import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import pe.oro.zerolag.data.IconCache
import pe.oro.zerolag.data.LauncherPrefs
import pe.oro.zerolag.model.AppEntry
import pe.oro.zerolag.model.SplitPair
import pe.oro.zerolag.ui.AppAdapter
import pe.oro.zerolag.util.SystemOptimizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : AppCompatActivity() {

    private enum class Tab { HOME, APPS, SPLIT, VOLUME, BOOST }

    private lateinit var prefs: LauncherPrefs
    private lateinit var iconCache: IconCache
    private lateinit var audioManager: AudioManager
    private val bgExecutor = Executors.newFixedThreadPool(2)

    private var allApps: List<AppEntry> = emptyList()
    private var currentTab: Tab = Tab.HOME

    // Panels
    private lateinit var panelHome: View
    private lateinit var panelApps: View
    private lateinit var panelSplit: View
    private lateinit var panelVolume: View
    private lateinit var panelBoost: View

    // Nav tabs
    private lateinit var navHome: TextView
    private lateinit var navApps: TextView
    private lateinit var navSplit: TextView
    private lateinit var navVolume: TextView
    private lateinit var navBoost: TextView

    // Home views
    private lateinit var tvDateStatus: TextView
    private lateinit var tvHomeVolLabel: TextView
    private lateinit var seekHomeMedia: SeekBar
    private lateinit var rvFavorites: RecyclerView
    private lateinit var favAdapter: AppAdapter

    // Apps views
    private lateinit var etSearch: EditText
    private lateinit var rvApps: RecyclerView
    private lateinit var appsAdapter: AppAdapter

    // Split views
    private lateinit var tvSplitState: TextView
    private lateinit var btnPickApp1: TextView
    private lateinit var btnPickApp2: TextView
    private lateinit var containerSavedPairs: LinearLayout
    private var selectedSplitApp1: AppEntry? = null
    private var selectedSplitApp2: AppEntry? = null

    // Volume views
    private lateinit var containerVolumeChannels: LinearLayout
    private data class VolumeRowRef(
        val streamType: Int,
        val title: String,
        val tvValue: TextView,
        val seekBar: SeekBar
    )
    private val volumeRows = mutableListOf<VolumeRowRef>()

    // Boost views
    private lateinit var tvRamStats: TextView
    private lateinit var progressRam: ProgressBar
    private lateinit var tvBoostFeedback: TextView
    private lateinit var switchUltraLight: SwitchCompat
    private lateinit var tvSecurityAudit: TextView

    private val systemReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_PACKAGE_ADDED,
                Intent.ACTION_PACKAGE_REMOVED,
                Intent.ACTION_PACKAGE_CHANGED -> loadInstalledAppsAsync()
                "android.media.VOLUME_CHANGED_ACTION" -> refreshAllVolumeControls()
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
        setupNavigation()
        setupRecyclerViews()
        setupHomeVolumeWidget()
        setupSplitScreenPanel()
        setupPrecisionVolumePanel()
        setupBoostPanel()
        registerReceivers()

        // En un launcher, el botón Atrás vuelve al Inicio en lugar de cerrar la app
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (currentTab != Tab.HOME) {
                    switchTab(Tab.HOME)
                }
            }
        })

        loadInstalledAppsAsync()
        refreshHomeStatus()
        refreshAllVolumeControls()
    }

    override fun onResume() {
        super.onResume()
        refreshHomeStatus()
        refreshAllVolumeControls()
        updateMultiWindowBanner()
        if (currentTab == Tab.BOOST) {
            refreshBoostStats()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            unregisterReceiver(systemReceiver)
        } catch (_: Exception) {
        }
        bgExecutor.shutdownNow()
    }

    private fun bindViews() {
        panelHome = findViewById(R.id.panelHome)
        panelApps = findViewById(R.id.panelApps)
        panelSplit = findViewById(R.id.panelSplit)
        panelVolume = findViewById(R.id.panelVolume)
        panelBoost = findViewById(R.id.panelBoost)

        navHome = findViewById(R.id.navHome)
        navApps = findViewById(R.id.navApps)
        navSplit = findViewById(R.id.navSplit)
        navVolume = findViewById(R.id.navVolume)
        navBoost = findViewById(R.id.navBoost)

        tvDateStatus = findViewById(R.id.tvDateStatus)
        tvHomeVolLabel = findViewById(R.id.tvHomeVolLabel)
        seekHomeMedia = findViewById(R.id.seekHomeMedia)
        rvFavorites = findViewById(R.id.rvFavorites)

        etSearch = findViewById(R.id.etSearch)
        rvApps = findViewById(R.id.rvApps)

        tvSplitState = findViewById(R.id.tvSplitState)
        btnPickApp1 = findViewById(R.id.btnPickApp1)
        btnPickApp2 = findViewById(R.id.btnPickApp2)
        containerSavedPairs = findViewById(R.id.containerSavedPairs)

        containerVolumeChannels = findViewById(R.id.containerVolumeChannels)

        tvRamStats = findViewById(R.id.tvRamStats)
        progressRam = findViewById(R.id.progressRam)
        tvBoostFeedback = findViewById(R.id.tvBoostFeedback)
        switchUltraLight = findViewById(R.id.switchUltraLight)
        tvSecurityAudit = findViewById(R.id.tvSecurityAudit)
    }

    private fun setupNavigation() {
        navHome.setOnClickListener { switchTab(Tab.HOME) }
        navApps.setOnClickListener { switchTab(Tab.APPS) }
        navSplit.setOnClickListener { switchTab(Tab.SPLIT) }
        navVolume.setOnClickListener { switchTab(Tab.VOLUME) }
        navBoost.setOnClickListener { switchTab(Tab.BOOST) }

        findViewById<View>(R.id.tvBankSafeBadge).setOnClickListener {
            switchTab(Tab.BOOST)
        }
    }

    private fun switchTab(tab: Tab) {
        currentTab = tab
        panelHome.visibility = if (tab == Tab.HOME) View.VISIBLE else View.GONE
        panelApps.visibility = if (tab == Tab.APPS) View.VISIBLE else View.GONE
        panelSplit.visibility = if (tab == Tab.SPLIT) View.VISIBLE else View.GONE
        panelVolume.visibility = if (tab == Tab.VOLUME) View.VISIBLE else View.GONE
        panelBoost.visibility = if (tab == Tab.BOOST) View.VISIBLE else View.GONE

        val activeColor = ContextCompat.getColor(this, R.color.accent_cyan)
        val idleColor = ContextCompat.getColor(this, R.color.text_secondary)

        navHome.setTextColor(if (tab == Tab.HOME) activeColor else idleColor)
        navApps.setTextColor(if (tab == Tab.APPS) activeColor else idleColor)
        navSplit.setTextColor(if (tab == Tab.SPLIT) activeColor else idleColor)
        navVolume.setTextColor(if (tab == Tab.VOLUME) activeColor else idleColor)
        navBoost.setTextColor(if (tab == Tab.BOOST) activeColor else idleColor)

        when (tab) {
            Tab.HOME -> {
                refreshHomeStatus()
                refreshAllVolumeControls()
            }
            Tab.SPLIT -> {
                updateMultiWindowBanner()
                renderSavedPairs()
            }
            Tab.VOLUME -> refreshAllVolumeControls()
            Tab.BOOST -> refreshBoostStats()
            Tab.APPS -> Unit
        }
    }

    private fun setupRecyclerViews() {
        val ultraLight = prefs.isUltraLightMode

        favAdapter = AppAdapter(
            pm = packageManager,
            iconCache = iconCache,
            executor = bgExecutor,
            onClick = { launchApp(it.packageName, adjacent = isInMultiWindowMode) },
            onLongClick = { showAppOptionsDialog(it) }
        ).apply { ultraLightMode = ultraLight }

        rvFavorites.layoutManager = LinearLayoutManager(this)
        rvFavorites.setHasFixedSize(true)
        rvFavorites.setItemViewCacheSize(16)
        rvFavorites.adapter = favAdapter

        appsAdapter = AppAdapter(
            pm = packageManager,
            iconCache = iconCache,
            executor = bgExecutor,
            onClick = { launchApp(it.packageName, adjacent = isInMultiWindowMode) },
            onLongClick = { showAppOptionsDialog(it) }
        ).apply { ultraLightMode = ultraLight }

        rvApps.layoutManager = LinearLayoutManager(this)
        rvApps.setHasFixedSize(true)
        rvApps.setItemViewCacheSize(24)
        rvApps.adapter = appsAdapter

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
                updateAppLists()
            }
        }
    }

    private fun updateAppLists() {
        val favs = allApps.filter { it.isFavorite }
        val homeList = if (favs.isNotEmpty()) favs else allApps.take(8)
        favAdapter.submitList(homeList)
        filterApps(etSearch.text?.toString().orEmpty())
    }

    private fun filterApps(query: String) {
        val q = query.trim().lowercase(Locale.getDefault())
        val filtered = if (q.isEmpty()) {
            allApps
        } else {
            allApps.filter { it.label.lowercase(Locale.getDefault()).contains(q) }
        }
        appsAdapter.submitList(filtered)
    }

    private fun launchApp(packageName: String, adjacent: Boolean = false) {
        val launchIntent = packageManager.getLaunchIntentForPackage(packageName)
        if (launchIntent == null) {
            Toast.makeText(this, "No se pudo abrir la aplicación", Toast.LENGTH_SHORT).show()
            return
        }
        launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (adjacent) {
            launchIntent.addFlags(
                Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or Intent.FLAG_ACTIVITY_MULTIPLE_TASK
            )
        }
        try {
            startActivity(launchIntent)
        } catch (_: Exception) {
            Toast.makeText(this, "Error al iniciar la aplicación", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showAppOptionsDialog(app: AppEntry) {
        val favAction = if (app.isFavorite) "Quitar de Favoritos" else "Fijar en Favoritos"
        val options = arrayOf(
            favAction,
            "Abrir en ventana adyacente (Dividida)",
            "Información de la App (Forzar detención / Caché)",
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
                        updateAppLists()
                    }
                    1 -> launchApp(app.packageName, adjacent = true)
                    2 -> {
                        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.parse("package:${app.packageName}")
                        }
                        startActivity(intent)
                    }
                    3 -> {
                        val intent = Intent(Intent.ACTION_DELETE).apply {
                            data = Uri.parse("package:${app.packageName}")
                        }
                        startActivity(intent)
                    }
                }
            }
            .show()
    }

    // =========================================================================
    // CONTROL DE VOLUMEN PRECISO (MÍNIMO REAL 1 / SILENCIO 0 / PASO A PASO)
    // =========================================================================
    private fun setupHomeVolumeWidget() {
        val maxMedia = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        seekHomeMedia.max = maxMedia

        seekHomeMedia.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) {
                    setStreamVolumeSafe(AudioManager.STREAM_MUSIC, progress)
                    refreshAllVolumeControls()
                }
            }
            override fun onStartTrackingTouch(seekBar: SeekBar?) = Unit
            override fun onStopTrackingTouch(seekBar: SeekBar?) = Unit
        })

        findViewById<View>(R.id.btnHomeVolMute).setOnClickListener {
            setStreamVolumeSafe(AudioManager.STREAM_MUSIC, 0)
            refreshAllVolumeControls()
        }
        findViewById<View>(R.id.btnHomeVolMin).setOnClickListener {
            setStreamVolumeSafe(AudioManager.STREAM_MUSIC, 1)
            refreshAllVolumeControls()
        }
        findViewById<View>(R.id.btnHomeVolDown).setOnClickListener {
            stepStreamVolume(AudioManager.STREAM_MUSIC, -1)
        }
        findViewById<View>(R.id.btnHomeVolUp).setOnClickListener {
            stepStreamVolume(AudioManager.STREAM_MUSIC, +1)
        }
    }

    private fun setupPrecisionVolumePanel() {
        val channels = listOf(
            AudioManager.STREAM_MUSIC to "Multimedia (Videos, Música, Juegos)",
            AudioManager.STREAM_RING to "Tono de Llamada",
            AudioManager.STREAM_ALARM to "Alarmas",
            AudioManager.STREAM_NOTIFICATION to "Notificaciones"
        )

        val inflater = LayoutInflater.from(this)
        containerVolumeChannels.removeAllViews()
        volumeRows.clear()

        for ((stream, title) in channels) {
            val rowView = inflater.inflate(R.layout.item_volume_channel, containerVolumeChannels, false)
            val tvTitle = rowView.findViewById<TextView>(R.id.tvChannelTitle)
            val tvValue = rowView.findViewById<TextView>(R.id.tvChannelValue)
            val seekBar = rowView.findViewById<SeekBar>(R.id.seekChannel)

            tvTitle.text = title
            seekBar.max = audioManager.getStreamMaxVolume(stream)

            seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar?, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        setStreamVolumeSafe(stream, progress)
                        refreshAllVolumeControls()
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar?) = Unit
                override fun onStopTrackingTouch(sb: SeekBar?) = Unit
            })

            rowView.findViewById<View>(R.id.btnChZero).setOnClickListener {
                setStreamVolumeSafe(stream, 0)
                refreshAllVolumeControls()
            }
            rowView.findViewById<View>(R.id.btnChMin).setOnClickListener {
                setStreamVolumeSafe(stream, 1)
                refreshAllVolumeControls()
            }
            rowView.findViewById<View>(R.id.btnChMinus).setOnClickListener {
                stepStreamVolume(stream, -1)
            }
            rowView.findViewById<View>(R.id.btnChPlus).setOnClickListener {
                stepStreamVolume(stream, +1)
            }

            volumeRows.add(VolumeRowRef(stream, title, tvValue, seekBar))
            containerVolumeChannels.addView(rowView)
        }

        findViewById<View>(R.id.btnPresetSilence).setOnClickListener {
            setStreamVolumeSafe(AudioManager.STREAM_MUSIC, 0)
            setStreamVolumeSafe(AudioManager.STREAM_NOTIFICATION, 0)
            refreshAllVolumeControls()
            Toast.makeText(this, "Multimedia y notificaciones en 0", Toast.LENGTH_SHORT).show()
        }
        findViewById<View>(R.id.btnPresetWhisper).setOnClickListener {
            setStreamVolumeSafe(AudioManager.STREAM_MUSIC, 1)
            refreshAllVolumeControls()
            Toast.makeText(this, "Modo Susurro: volumen en nivel mínimo (1)", Toast.LENGTH_SHORT).show()
        }
        findViewById<View>(R.id.btnPresetMedium).setOnClickListener {
            val half = (audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC) / 2).coerceAtLeast(1)
            setStreamVolumeSafe(AudioManager.STREAM_MUSIC, half)
            refreshAllVolumeControls()
        }
    }

    private fun stepStreamVolume(streamType: Int, delta: Int) {
        val current = audioManager.getStreamVolume(streamType)
        val max = audioManager.getStreamMaxVolume(streamType)
        val target = (current + delta).coerceIn(0, max)
        setStreamVolumeSafe(streamType, target)
        refreshAllVolumeControls()
    }

    private fun setStreamVolumeSafe(streamType: Int, index: Int) {
        try {
            val max = audioManager.getStreamMaxVolume(streamType)
            val safe = index.coerceIn(0, max)
            audioManager.setStreamVolume(streamType, safe, 0)
        } catch (_: SecurityException) {
            Toast.makeText(this, "Activa No Molestar en Ajustes para silenciar tono", Toast.LENGTH_SHORT).show()
        }
    }

    private fun refreshAllVolumeControls() {
        val mediaCur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        val mediaMax = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val mediaPct = (mediaCur * 100) / mediaMax
        tvHomeVolLabel.text = "Volumen Multimedia: $mediaCur/$mediaMax ($mediaPct%)"
        seekHomeMedia.max = mediaMax
        seekHomeMedia.progress = mediaCur

        for (row in volumeRows) {
            val cur = audioManager.getStreamVolume(row.streamType)
            val max = audioManager.getStreamMaxVolume(row.streamType).coerceAtLeast(1)
            val pct = (cur * 100) / max
            row.seekBar.max = max
            row.seekBar.progress = cur
            row.tvValue.text = "$cur / $max ($pct%)"
        }
    }

    // =========================================================================
    // PANTALLA DIVIDIDA SEGURA (MULTI-VENTANA SIN ACCESIBILIDAD)
    // =========================================================================
    private fun setupSplitScreenPanel() {
        btnPickApp1.setOnClickListener {
            showAppPickerDialog("Elegir App 1") { app ->
                selectedSplitApp1 = app
                btnPickApp1.text = "App 1: ${app.label}"
            }
        }
        btnPickApp2.setOnClickListener {
            showAppPickerDialog("Elegir App 2 (Adyacente)") { app ->
                selectedSplitApp2 = app
                btnPickApp2.text = "App 2: ${app.label}"
            }
        }

        findViewById<View>(R.id.btnLaunchSplit).setOnClickListener {
            val a1 = selectedSplitApp1
            val a2 = selectedSplitApp2
            if (a1 == null || a2 == null) {
                Toast.makeText(this, "Selecciona ambas aplicaciones primero", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            launchSplitPair(a1.packageName, a2.packageName)
        }

        findViewById<View>(R.id.btnSavePair).setOnClickListener {
            val a1 = selectedSplitApp1
            val a2 = selectedSplitApp2
            if (a1 == null || a2 == null) {
                Toast.makeText(this, "Selecciona ambas aplicaciones para guardar", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val pair = SplitPair(
                id = "${a1.packageName}_${a2.packageName}",
                app1Pkg = a1.packageName,
                app1Label = a1.label,
                app2Pkg = a2.packageName,
                app2Label = a2.label
            )
            prefs.saveSplitPair(pair)
            renderSavedPairs()
            Toast.makeText(this, "Par guardado: ${a1.label} + ${a2.label}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun showAppPickerDialog(title: String, onPicked: (AppEntry) -> Unit) {
        if (allApps.isEmpty()) {
            Toast.makeText(this, "Cargando lista de apps...", Toast.LENGTH_SHORT).show()
            return
        }
        val names = allApps.map { it.label }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(names) { _, which ->
                onPicked(allApps[which])
            }
            .show()
    }

    private fun launchSplitPair(pkg1: String, pkg2: String) {
        val intent1 = packageManager.getLaunchIntentForPackage(pkg1)
        val intent2 = packageManager.getLaunchIntentForPackage(pkg2)
        if (intent1 == null || intent2 == null) {
            Toast.makeText(this, "Una de las apps ya no está instalada", Toast.LENGTH_SHORT).show()
            return
        }
        intent1.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        intent2.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_LAUNCH_ADJACENT or
                Intent.FLAG_ACTIVITY_MULTIPLE_TASK
        )
        try {
            if (isInMultiWindowMode) {
                // Cuando ZeroLag ya está en pantalla dividida, lanzamos App 2 en la otra mitad y App 1 en esta
                startActivity(intent2)
                startActivity(intent1)
            } else {
                // Lanzamos ambas con flag adyacente; si el sistema está en pantalla completa,
                // se abre App 1 y avisamos cómo fijar la división nativa en 1 paso.
                startActivity(intent1)
                startActivity(intent2)
                Toast.makeText(
                    this,
                    "Tip: Para dividir 50/50 sin Accesibilidad, abre Recientes → ícono de ZeroLag → Pantalla dividida",
                    Toast.LENGTH_LONG
                ).show()
            }
        } catch (_: Exception) {
            Toast.makeText(this, "No se pudo lanzar el par en pantalla dividida", Toast.LENGTH_SHORT).show()
        }
    }

    private fun updateMultiWindowBanner() {
        tvSplitState.text = if (isInMultiWindowMode) {
            "Estado: ¡Pantalla dividida ACTIVA! Toca cualquier par para abrir las 2 apps en paralelo."
        } else {
            "Estado: Pantalla completa (100% libre de Accesibilidad para bancos)."
        }
    }

    private fun renderSavedPairs() {
        containerSavedPairs.removeAllViews()
        val pairs = prefs.getSplitPairs()
        if (pairs.isEmpty()) {
            val empty = TextView(this).apply {
                text = "Aún no tienes pares guardados. Elige 2 apps arriba y pulsa 'Guardar Par'."
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_secondary))
                textSize = 13f
                setPadding(4, 8, 4, 8)
            }
            containerSavedPairs.addView(empty)
            return
        }

        for (pair in pairs) {
            val tv = TextView(this).apply {
                text = "${pair.app1Label}  +  ${pair.app2Label}"
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
                textSize = 14f
                setBackgroundResource(R.drawable.bg_card)
                setPadding(36, 32, 36, 32)
                val params = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = 18 }
                layoutParams = params
                setOnClickListener { launchSplitPair(pair.app1Pkg, pair.app2Pkg) }
                setOnLongClickListener {
                    AlertDialog.Builder(this@MainActivity)
                        .setTitle("Eliminar par")
                        .setMessage("¿Quitar ${pair.app1Label} + ${pair.app2Label}?")
                        .setPositiveButton("Eliminar") { _, _ ->
                            prefs.removeSplitPair(pair.id)
                            renderSavedPairs()
                        }
                        .setNegativeButton("Cancelar", null)
                        .show()
                    true
                }
            }
            containerSavedPairs.addView(tv)
        }
    }

    // =========================================================================
    // TURBO BOOST & AUDITORÍA BANCARIA
    // =========================================================================
    private fun setupBoostPanel() {
        switchUltraLight.isChecked = prefs.isUltraLightMode
        switchUltraLight.setOnCheckedChangeListener { _, isChecked ->
            prefs.isUltraLightMode = isChecked
            favAdapter.ultraLightMode = isChecked
            appsAdapter.ultraLightMode = isChecked
            if (isChecked) {
                iconCache.clear()
                Toast.makeText(this, "Modo Ultra-Fluido activado (caché de íconos liberada)", Toast.LENGTH_SHORT).show()
            }
        }

        findViewById<View>(R.id.btnRunBoost).setOnClickListener {
            val before = SystemOptimizer.getRamSnapshot(this)
            iconCache.clear()
            val cleaned = SystemOptimizer.runSafeBoost(this, allApps.map { it.packageName })
            val after = SystemOptimizer.getRamSnapshot(this)
            val diff = (after.availableMb - before.availableMb).coerceAtLeast(0L)
            tvBoostFeedback.text = "Optimización lista: $cleaned procesos revisados · +${diff} MB liberados."
            refreshBoostStats()
            refreshHomeStatus()
        }

        findViewById<View>(R.id.btnOpenDevOptions).setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
            } catch (_: Exception) {
                Toast.makeText(
                    this,
                    "Activa primero Opciones de Desarrollador en Ajustes → Acerca del teléfono → toca 7 veces Número de compilación",
                    Toast.LENGTH_LONG
                ).show()
                startActivity(Intent(Settings.ACTION_DEVICE_INFO_SETTINGS))
            }
        }

        findViewById<View>(R.id.btnOpenAppsSettings).setOnClickListener {
            startActivity(Intent(Settings.ACTION_APPLICATION_SETTINGS))
        }

        findViewById<View>(R.id.btnSetDefaultHome).setOnClickListener {
            try {
                startActivity(Intent(Settings.ACTION_HOME_SETTINGS))
            } catch (_: Exception) {
                val chooser = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_HOME)
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                startActivity(chooser)
            }
        }

        tvSecurityAudit.text = SystemOptimizer.buildSecurityAuditReport(this)
    }

    private fun refreshBoostStats() {
        val snap = SystemOptimizer.getRamSnapshot(this)
        val status = if (snap.isLowMemory) "⚠ Memoria baja" else "Estable"
        tvRamStats.text = "RAM libre: ${snap.availableMb} MB / ${snap.totalMb} MB (${snap.usedPercent}% en uso · $status)"
        progressRam.progress = snap.usedPercent
        tvSecurityAudit.text = SystemOptimizer.buildSecurityAuditReport(this)
    }

    private fun refreshHomeStatus() {
        val dateText = SimpleDateFormat("EEEE d 'de' MMMM", Locale("es", "PE"))
            .format(Date())
            .replaceFirstChar { it.uppercase() }
        val snap = SystemOptimizer.getRamSnapshot(this)
        val bm = getSystemService(Context.BATTERY_SERVICE) as BatteryManager
        val batteryPct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        val batText = if (batteryPct in 0..100) " · Bat $batteryPct%" else ""
        tvDateStatus.text = "$dateText · RAM libre ${snap.availableMb} MB$batText"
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
}
