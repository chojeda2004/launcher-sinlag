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

class AppAdapter(
    private val pm: PackageManager,
    private val iconCache: IconCache,
    private val executor: ExecutorService,
    private val onClick: (AppEntry) -> Unit,
    private val onLongClick: (AppEntry) -> Unit
) : RecyclerView.Adapter<AppAdapter.AppViewHolder>() {

    private val items = mutableListOf<AppEntry>()
    private val mainHandler = Handler(Looper.getMainLooper())
    var ultraLightMode: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                notifyDataSetChanged()
            }
        }

    fun submitList(newItems: List<AppEntry>) {
        items.clear()
        items.addAll(newItems)
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_app, parent, false)
        return AppViewHolder(view)
    }

    override fun onBindViewHolder(holder: AppViewHolder, position: Int) {
        val app = items[position]
        holder.tvName.text = app.label
        holder.tvStar.visibility = if (app.isFavorite) View.VISIBLE else View.GONE

        if (ultraLightMode) {
            holder.ivIcon.visibility = View.GONE
            holder.ivIcon.setImageDrawable(null)
        } else {
            holder.ivIcon.visibility = View.VISIBLE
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
        }

        holder.itemView.setOnClickListener { onClick(app) }
        holder.itemView.setOnLongClickListener {
            onLongClick(app)
            true
        }
    }

    override fun getItemCount(): Int = items.size

    class AppViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val ivIcon: ImageView = view.findViewById(R.id.ivAppIcon)
        val tvName: TextView = view.findViewById(R.id.tvAppName)
        val tvStar: TextView = view.findViewById(R.id.tvFavStar)
    }
}
