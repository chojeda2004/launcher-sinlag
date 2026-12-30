package pe.oro.zerolag.data

import android.content.Context
import pe.oro.zerolag.model.SplitPair

class LauncherPrefs(context: Context) {

    private val prefs = context.getSharedPreferences("zerolag_prefs", Context.MODE_PRIVATE)

    fun getFavorites(): MutableSet<String> {
        return prefs.getStringSet(KEY_FAVORITES, emptySet())?.toMutableSet() ?: mutableSetOf()
    }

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

    var isUltraLightMode: Boolean
        get() = prefs.getBoolean(KEY_ULTRA_LIGHT, false)
        set(value) = prefs.edit().putBoolean(KEY_ULTRA_LIGHT, value).apply()

    fun getSplitPairs(): List<SplitPair> {
        val raw = prefs.getStringSet(KEY_SPLIT_PAIRS, emptySet()) ?: emptySet()
        return raw.mapNotNull { entry ->
            val parts = entry.split("|")
            if (parts.size == 5) {
                SplitPair(parts[0], parts[1], parts[2], parts[3], parts[4])
            } else {
                null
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
            pair.app2Label.replace("|", " ")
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
        private const val KEY_ULTRA_LIGHT = "ultra_light_mode"
        private const val KEY_SPLIT_PAIRS = "split_pairs"
    }
}
