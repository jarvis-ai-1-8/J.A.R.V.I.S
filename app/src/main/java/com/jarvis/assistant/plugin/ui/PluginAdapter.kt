package com.jarvis.assistant.plugin.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.jarvis.assistant.R
import com.jarvis.assistant.plugin.model.PluginConnectionState
import com.jarvis.assistant.plugin.model.PluginEntry
import com.jarvis.assistant.plugin.model.PluginInstallState

class PluginAdapter(
    private val onPrimaryAction: (PluginEntry) -> Unit,
    private val onSecondaryAction: (PluginEntry) -> Unit,
    private val onDetails: (PluginEntry) -> Unit
) : ListAdapter<PluginEntry, PluginAdapter.PluginViewHolder>(DIFF) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PluginViewHolder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_plugin, parent, false)
        return PluginViewHolder(view, onPrimaryAction, onSecondaryAction, onDetails)
    }

    override fun onBindViewHolder(holder: PluginViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    class PluginViewHolder(
        itemView: View,
        private val onPrimaryAction: (PluginEntry) -> Unit,
        private val onSecondaryAction: (PluginEntry) -> Unit,
        private val onDetails: (PluginEntry) -> Unit
    ) : RecyclerView.ViewHolder(itemView) {
        private val tvName: TextView = itemView.findViewById(R.id.tvPluginName)
        private val tvProvider: TextView = itemView.findViewById(R.id.tvPluginProvider)
        private val tvStatus: TextView = itemView.findViewById(R.id.tvPluginStatus)
        private val tvDescription: TextView = itemView.findViewById(R.id.tvPluginDescription)
        private val tvCapabilities: TextView = itemView.findViewById(R.id.tvPluginCapabilities)
        private val tvConnection: TextView = itemView.findViewById(R.id.tvPluginConnection)
        private val btnDetails: MaterialButton = itemView.findViewById(R.id.btnDetails)
        private val btnSecondary: MaterialButton = itemView.findViewById(R.id.btnSecondaryAction)
        private val btnPrimary: MaterialButton = itemView.findViewById(R.id.btnPrimaryAction)

        fun bind(entry: PluginEntry) {
            val def = entry.definition
            val state = entry.state

            tvName.text = def.name
            tvProvider.text = "${def.provider} • v${def.version}"
            tvDescription.text = def.description
            tvCapabilities.text = "Capabilities: " + def.capabilities.joinToString(", ") { it.name }

            val connectionLabel = when (state.connectionState) {
                PluginConnectionState.NOT_REQUIRED -> "Connection: Not required"
                PluginConnectionState.DISCONNECTED -> "Connection: Disconnected"
                PluginConnectionState.CONNECTED -> "Connection: Connected"
            }
            tvConnection.text = connectionLabel

            tvStatus.text = when {
                state.installState == PluginInstallState.AVAILABLE -> "Available"
                state.isEnabled() && state.connectionState == PluginConnectionState.CONNECTED -> "Enabled • Connected"
                state.isEnabled() && state.connectionState == PluginConnectionState.DISCONNECTED -> "Enabled • Disconnected"
                state.isEnabled() -> "Enabled"
                state.isInstalled() && state.connectionState == PluginConnectionState.CONNECTED -> "Installed • Connected"
                state.isInstalled() && state.connectionState == PluginConnectionState.DISCONNECTED -> "Installed • Disconnected"
                state.isInstalled() -> "Installed • Disabled"
                else -> "Available"
            }

            btnDetails.setOnClickListener { onDetails(entry) }

            if (!state.isInstalled()) {
                btnPrimary.visibility = View.VISIBLE
                btnPrimary.text = "Install"
                btnPrimary.setOnClickListener { onPrimaryAction(entry) }

                btnSecondary.visibility = View.GONE
            } else {
                btnPrimary.visibility = View.VISIBLE
                btnPrimary.text = if (state.isEnabled()) "Disable" else "Enable"
                btnPrimary.setOnClickListener { onPrimaryAction(entry) }

                btnSecondary.visibility = View.VISIBLE
                btnSecondary.text = "Uninstall"
                btnSecondary.setOnClickListener { onSecondaryAction(entry) }
            }
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<PluginEntry>() {
            override fun areItemsTheSame(oldItem: PluginEntry, newItem: PluginEntry): Boolean {
                return oldItem.definition.id == newItem.definition.id
            }

            override fun areContentsTheSame(oldItem: PluginEntry, newItem: PluginEntry): Boolean {
                return oldItem == newItem
            }
        }
    }
}
