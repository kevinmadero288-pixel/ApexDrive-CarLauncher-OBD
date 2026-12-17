package com.carlauncher.optimizer.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.carlauncher.contracts.launcher.InstalledAppInfo
import com.carlauncher.optimizer.R
import com.carlauncher.optimizer.databinding.ItemOptimizerAppBinding

class InstalledAppAdapter(
    private val onOpenAppInfo: (InstalledAppInfo) -> Unit
) : ListAdapter<InstalledAppInfo, InstalledAppAdapter.AppViewHolder>(DiffCallback) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AppViewHolder {
        val binding = ItemOptimizerAppBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return AppViewHolder(binding)
    }

    override fun onBindViewHolder(holder: AppViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class AppViewHolder(
        private val binding: ItemOptimizerAppBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(item: InstalledAppInfo) {
            val ctx = binding.root.context
            binding.tvAppName.text = item.label
            val tag = if (item.isSystemApp || item.isSuggestedOemApp) {
                ctx.getString(R.string.opt_tag_oem)
            } else {
                ctx.getString(R.string.opt_tag_user)
            }
            binding.tvAppMeta.text = "$tag • ${item.packageName}"
            binding.btnAppInfo.setOnClickListener { onOpenAppInfo(item) }
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<InstalledAppInfo>() {
        override fun areItemsTheSame(oldItem: InstalledAppInfo, newItem: InstalledAppInfo): Boolean =
            oldItem.packageName == newItem.packageName

        override fun areContentsTheSame(oldItem: InstalledAppInfo, newItem: InstalledAppInfo): Boolean =
            oldItem == newItem
    }
}
