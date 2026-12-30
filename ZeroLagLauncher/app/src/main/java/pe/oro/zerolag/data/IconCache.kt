package pe.oro.zerolag.data

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.LruCache

/**
 * Caché LRU ultraligera que redimensiona los íconos a 48dp para evitar
 * picos de RAM y pausas de Garbage Collector en dispositivos con poca memoria.
 */
class IconCache(context: Context) {

    private val iconPx: Int = (40 * context.resources.displayMetrics.density).toInt().coerceAtLeast(48)
    private val cache: LruCache<String, Bitmap>

    init {
        val maxKb = (Runtime.getRuntime().maxMemory() / 1024L).toInt()
        val cacheKb = (maxKb / 16).coerceIn(1024, 6144)
        cache = object : LruCache<String, Bitmap>(cacheKb) {
            override fun sizeOf(key: String, value: Bitmap): Int {
                return value.byteCount / 1024
            }
        }
    }

    fun get(packageName: String): Bitmap? = cache.get(packageName)

    fun loadAndCache(pm: PackageManager, packageName: String): Bitmap? {
        cache.get(packageName)?.let { return it }
        return try {
            val drawable = pm.getApplicationIcon(packageName)
            val bmp = drawableToScaledBitmap(drawable, iconPx)
            cache.put(packageName, bmp)
            bmp
        } catch (_: Exception) {
            null
        }
    }

    fun clear() {
        cache.evictAll()
    }

    private fun drawableToScaledBitmap(drawable: Drawable, size: Int): Bitmap {
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            val src = drawable.bitmap
            if (src.width <= size && src.height <= size) {
                return src
            }
            return Bitmap.createScaledBitmap(src, size, size, true)
        }
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bitmap
    }
}
