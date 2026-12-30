package pe.oro.zerolag.util

import android.app.ActivityManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build

data class RamSnapshot(
    val availableMb: Long,
    val totalMb: Long,
    val usedPercent: Int,
    val isLowMemory: Boolean
)

object SystemOptimizer {

    fun getRamSnapshot(context: Context): RamSnapshot {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val info = ActivityManager.MemoryInfo()
        am.getMemoryInfo(info)
        val availMb = info.availMem / (1024L * 1024L)
        val totalMb = (info.totalMem / (1024L * 1024L)).coerceAtLeast(1L)
        val usedPct = (((totalMb - availMb) * 100L) / totalMb).toInt().coerceIn(0, 100)
        return RamSnapshot(availMb, totalMb, usedPct, info.lowMemory)
    }

    /**
     * Limpieza 100% nativa y segura: cierra procesos secundarios inactivos
     * mediante API oficial sin Root ni Accesibilidad.
     */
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

    /**
     * Auditoría en vivo que verifica qué permisos tiene el launcher
     * para confirmar compatibilidad con apps de banca móvil.
     */
    fun buildSecurityAuditReport(context: Context): String {
        val pm = context.packageManager
        val requested = try {
            val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.getPackageInfo(
                    context.packageName,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_PERMISSIONS.toLong())
                )
            } else {
                @Suppress("DEPRECATION")
                pm.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
            }
            pkgInfo.requestedPermissions?.toSet() ?: emptySet()
        } catch (_: Exception) {
            emptySet()
        }

        val hasOverlay = requested.contains("android.permission.SYSTEM_ALERT_WINDOW")
        val hasAccessibility = requested.contains("android.permission.BIND_ACCESSIBILITY_SERVICE")
        val hasInternet = requested.contains("android.permission.INTERNET")
        val hasQueryAll = requested.contains("android.permission.QUERY_ALL_PACKAGES")

        return buildString {
            appendLine(if (!hasOverlay) "✓ Sin capas flotantes (Overlay) — Anti-tapjacking limpio" else "✗ Overlay detectado")
            appendLine(if (!hasAccessibility) "✓ Sin Servicio de Accesibilidad — Bancos no bloquean" else "✗ Accesibilidad detectada")
            appendLine(if (!hasInternet) "✓ Sin permiso de Internet — 100% offline y privado" else "✗ Internet detectado")
            append(if (!hasQueryAll) "✓ Sin QUERY_ALL_PACKAGES — Solo consulta apps lanzables" else "✗ QUERY_ALL_PACKAGES detectado")
        }
    }
}
