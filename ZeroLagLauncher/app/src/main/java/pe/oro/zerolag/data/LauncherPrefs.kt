package pe.oro.zerolag.data

import android.content.Context
import pe.oro.zerolag.model.SplitPair

class LauncherPrefs(context: Context) {

    private val prefs = context.getSharedPreferences("zerolag_v2_prefs", Context.MODE_PRIVATE)

    fun getFavorites(): MutableSet<String> =
        prefs.getStringSet(KEY_FAVORITES, emptySet())?.toMutableSet() ?: mutableSetOf()

    fun toggleFavorite(packageName: String): Boolean {
        val current = getFavorites()
        val added = if (current.contains(packageName)) {
            current.remove(packageName)
            false
        } else {
            current.add(packageName)
            true
        }
        prefs.edit().putStringSet(KEY_FAVORITES, current).apply()
        return added
    }

    var isCustomVolumeEnabled: Boolean
        get() = prefs.getBoolean(KEY_CUSTOM_VOLUME, true)
        set(value) = prefs.edit().putBoolean(KEY_CUSTOM_VOLUME, value).apply()

    var isEdgeHandleEnabled: Boolean
        get() = prefs.getBoolean(KEY_EDGE_HANDLE, true)
        set(value) = prefs.edit().putBoolean(KEY_EDGE_HANDLE, value).apply()

    var isBankAutoHideEnabled: Boolean
        get() = prefs.getBoolean(KEY_BANK_AUTOHIDE, true)
        set(value) = prefs.edit().putBoolean(KEY_BANK_AUTOHIDE, value).apply()

    var isUltraLowEnabled: Boolean
        get() = prefs.getBoolean(KEY_ULTRA_LOW, false)
        set(value) = prefs.edit().putBoolean(KEY_ULTRA_LOW, value).apply()

    fun getSplitPairs(): List<SplitPair> {
        val raw = prefs.getStringSet(KEY_SPLIT_PAIRS, emptySet()) ?: emptySet()
        return raw.mapNotNull { entry ->
            val parts = entry.split("|")
            when (parts.size) {
                7 -> SplitPair(parts[0], parts[1], parts[2], parts[3], parts[4], parts[5], parts[6])
                5 -> SplitPair(parts[0], parts[1], parts[2], parts[3], parts[4])
                else -> null
            }
        }.sortedBy { it.app1Label.lowercase() }
    }

    fun saveSplitPair(pair: SplitPair) {
        val current = prefs.getStringSet(KEY_SPLIT_PAIRS, emptySet())?.toMutableSet() ?: mutableSetOf()
        val encoded = listOf(
            pair.id,
            pair.app1Pkg,
            pair.app1Label.replace("|", " "),
            pair.app2Pkg,
            pair.app2Label.replace("|", " "),
            pair.app1Act.replace("|", " "),
            pair.app2Act.replace("|", " ")
        ).joinToString("|")
        current.add(encoded)
        prefs.edit().putStringSet(KEY_SPLIT_PAIRS, current).apply()
    }

    fun removeSplitPair(pairId: String) {
        val current = prefs.getStringSet(KEY_SPLIT_PAIRS, emptySet())?.toMutableSet() ?: mutableSetOf()
        current.removeAll { it.startsWith("$pairId|") }
        prefs.edit().putStringSet(KEY_SPLIT_PAIRS, current).apply()
    }

    companion object {
        private const val KEY_FAVORITES = "favorites"
        private const val KEY_CUSTOM_VOLUME = "custom_volume"
        private const val KEY_EDGE_HANDLE = "edge_handle"
        private const val KEY_BANK_AUTOHIDE = "bank_autohide"
        private const val KEY_SPLIT_PAIRS = "split_pairs"
        private const val KEY_ULTRA_LOW = "ultra_low_volume"
    }
}
