package pe.oro.zerolag.ui

import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import pe.oro.zerolag.R
import pe.oro.zerolag.data.IconCache
import pe.oro.zerolag.model.AppEntry
import java.util.concurrent.ExecutorService

class AppGridAdapter(
    private val pm: PackageManager,
    private val iconCache: IconCache,
    private val executor: ExecutorService,
    private val onClick: (AppEntry) -> Unit,
    private val onLongClick: (AppEntry) -> Unit
) : RecyclerView.Adapter<AppGridAdapter.GridViewHolder>() {

    private val items = mutableListOf<AppEntry>()
    private val mainHandler = Handler(Looper.getMainLooper())

    fun submitList(newItems: List<AppEntry>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): GridViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_app_grid, parent, false)
        return GridViewHolder(view)
    }

    override fun onBindViewHolder(holder: GridViewHolder, position: Int) {
        val app = items[position]
        holder.tvName.text = app.label
        holder.ivIcon.tag = app.packageName

        val cached = iconCache.get(app.packageName)
        if (cached != null) {
            holder.ivIcon.setImageBitmap(cached)
        } else {
            holder.ivIcon.setImageDrawable(null)
            executor.execute {
                val bmp = iconCache.loadAndCache(pm, app.packageName)
                if (bmp != null) {
                    mainHandler.post {
                        if (holder.ivIcon.tag == app.packageName) {
                            holder.ivIcon.setImageBitmap(bmp)
                        }
                    }
                }
            }
        }

        holder.itemView.setOnClickListener { onClick(app) }
        holder.itemView.setOnLongClickListener {
            onLongClick(app)
            true
        }
    }

    override fun getItemCount(): Int = items.size

    class GridViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val ivIcon: ImageView = view.findViewById(R.id.ivAppIcon)
        val tvName: TextView = view.findViewById(R.id.tvAppName)
    }
}
