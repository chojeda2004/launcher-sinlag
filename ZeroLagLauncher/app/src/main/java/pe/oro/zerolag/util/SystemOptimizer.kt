package pe.oro.zerolag.util

import android.app.ActivityManager
import android.content.Context

data class RamSnapshot(
    val availableMb: Long,
    val totalMb: Long,
    val usedPercent: Int,
    val isLowMemory: Boolean
)

object SystemOptimizer {

    private val bankingKeywords = listOf(
        "yape", "bcp", "interbank", "bbva", "scotiabank",
        "mibanco", "banbif", "plin", "izipay", "niubiz",
        "cajaarequipa", "cajapiura", "cajahuancayo", "pichincha", "falabella"
    )

    fun isLikelyBankingApp(packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false
        val lower = packageName.lowercase()
        return bankingKeywords.any { lower.contains(it) }
    }

    fun getRamSnapshot(context: Context): RamSnapshot {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        val availMb = info.availMem / (1024L * 1024L)
        val totalMb = (info.totalMem / (1024L * 1024L)).coerceAtLeast(1L)
        val usedPct = (((totalMb - availMb) * 100L) / totalMb).toInt().coerceIn(0, 100)
        return RamSnapshot(availMb, totalMb, usedPct, info.lowMemory)
    }

    fun runSafeBoost(context: Context, installedPackages: List<String>): Int {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val myPkg = context.packageName
        var cleaned = 0
        for (pkg in installedPackages) {
            if (pkg != myPkg) {
                try {
                    am.killBackgroundProcesses(pkg)
                    cleaned++
                } catch (_: Exception) {
                }
            }
        }
        System.gc()
        return cleaned
    }
}
