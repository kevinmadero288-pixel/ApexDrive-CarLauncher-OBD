package com.carlauncher.launcher.ui.drawer

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.carlauncher.contracts.launcher.InstalledAppInfo
import com.carlauncher.launcher.cache.IconCacheManager
import com.carlauncher.launcher.databinding.ItemDrawerAppBinding
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class AppDrawerAdapter(
    private val iconCacheManager: IconCacheManager,
    private val uiScope: CoroutineScope,
    private val onAppClick: (InstalledAppInfo) -> Unit,
    private val onAppLongClick: (InstalledAppInfo) -> Unit
) : ListAdapter<InstalledAppInfo, AppDrawerAdapter.AppGridViewHolder>(DiffCallback) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppGridViewHolder {
        val binding = ItemDrawerAppBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return AppGridViewHolder(binding)
    }

    override fun onBindViewHolder(holder: AppGridViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    override fun onViewRecycled(holder: AppGridViewHolder) {
        holder.cancelIconLoad()
        super.onViewRecycled(holder)
    }

    inner class AppGridViewHolder(
        private val binding: ItemDrawerAppBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        private var iconJob: Job? = null
        private var boundPackage: String? = null

        fun bind(app: InstalledAppInfo) {
            boundPackage = app.packageName
            binding.tvAppLabel.text = app.label

            iconJob?.cancel()
            val cached = iconCacheManager.getFromMemory(app.packageName)
            if (cached != null) {
                binding.ivAppIcon.setImageBitmap(cached)
            } else {
                binding.ivAppIcon.setImageResource(com.carlauncher.ui.R.drawable.ic_hmi_apps)
                iconJob = uiScope.launch {
                    val bmp = iconCacheManager.loadAppIcon(app.packageName)
                    if (bmp != null && boundPackage == app.packageName) {
                        binding.ivAppIcon.setImageBitmap(bmp)
                    }
                }
            }

            binding.itemAppRoot.setOnClickListener { onAppClick(app) }
            binding.itemAppRoot.setOnLongClickListener {
                onAppLongClick(app)
                true
            }
        }

        fun cancelIconLoad() {
            iconJob?.cancel()
            iconJob = null
            boundPackage = null
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<InstalledAppInfo>() {
        override fun areItemsTheSame(oldItem: InstalledAppInfo, newItem: InstalledAppInfo): Boolean =
            oldItem.packageName == newItem.packageName

        override fun areContentsTheSame(oldItem: InstalledAppInfo, newItem: InstalledAppInfo): Boolean =
            oldItem == newItem
    }
}
