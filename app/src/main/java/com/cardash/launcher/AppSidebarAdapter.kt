package com.cardash.launcher

import android.graphics.Color
import android.graphics.drawable.Drawable
import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.cardash.launcher.databinding.ItemSidebarAppBinding

data class AppItem(
    val label: String,
    val packageName: String,
    val icon: Drawable
)

class AppSidebarAdapter(
    private val onAppClick: (AppItem) -> Unit,
    private val onAppLongClick: (AppItem) -> Unit
) : RecyclerView.Adapter<AppSidebarAdapter.AppViewHolder>() {

    private var apps = listOf<AppItem>()
    private var isDayTheme = false

    fun submitList(newApps: List<AppItem>) {
        apps = newApps
        notifyDataSetChanged()
    }

    fun setDayTheme(dayMode: Boolean) {
        if (isDayTheme == dayMode) return
        isDayTheme = dayMode
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppViewHolder {
        val binding = ItemSidebarAppBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return AppViewHolder(binding)
    }

    override fun onBindViewHolder(holder: AppViewHolder, position: Int) {
        val app = apps[position]
        holder.binding.ivAppIcon.setImageDrawable(app.icon)
        holder.binding.tvAppName.text = app.label
        holder.binding.tvAppName.setTextColor(
            Color.parseColor(if (isDayTheme) "#243447" else "#94A3B8")
        )
        holder.binding.root.setOnClickListener { onAppClick(app) }
        holder.binding.root.setOnLongClickListener {
            onAppLongClick(app)
            true
        }
    }

    override fun getItemCount(): Int = apps.size

    class AppViewHolder(val binding: ItemSidebarAppBinding) : RecyclerView.ViewHolder(binding.root)
}
