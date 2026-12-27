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
import com.jarvis.assistant.plugin.mcp.McpServerState
import com.jarvis.assistant.plugin.mcp.McpServerStatus

class McpServerAdapter(
    private val onManage: (McpServerState) -> Unit,
    private val onConnect: (McpServerState) -> Unit,
    /**
     * Phase 9: authentication status line for OAuth-protected servers. Returns null for
     * servers that do not use OAuth (no line is shown). Must never return a token.
     */
    private val oauthStatusText: (com.jarvis.assistant.plugin.mcp.McpServerDefinition) -> String? = { null }
) : ListAdapter<McpServerState, McpServerAdapter.VH>(DIFF) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_mcp_server, parent, false)
        return VH(view, onManage, onConnect, oauthStatusText)
    }

    override fun onBindViewHolder(holder: VH, position: Int) = holder.bind(getItem(position))

    class VH(
        itemView: View,
        private val onManage: (McpServerState) -> Unit,
        private val onConnect: (McpServerState) -> Unit,
        private val oauthStatusText: (com.jarvis.assistant.plugin.mcp.McpServerDefinition) -> String?
    ) : RecyclerView.ViewHolder(itemView) {
        private val tvName: TextView = itemView.findViewById(R.id.tvMcpName)
        private val tvEndpoint: TextView = itemView.findViewById(R.id.tvMcpEndpoint)
        private val tvStatus: TextView = itemView.findViewById(R.id.tvMcpStatus)
        private val tvDetails: TextView = itemView.findViewById(R.id.tvMcpDetails)
        private val btnManage: MaterialButton = itemView.findViewById(R.id.btnMcpManage)
        private val btnConnect: MaterialButton = itemView.findViewById(R.id.btnMcpConnect)

        fun bind(state: McpServerState) {
            val def = state.definition
            tvName.text = def.name
            tvEndpoint.text = when (def.transport) {
                com.jarvis.assistant.plugin.mcp.McpTransportType.STREAMABLE_HTTP -> def.endpoint ?: "(no endpoint)"
                com.jarvis.assistant.plugin.mcp.McpTransportType.STDIO_MANAGED -> "Managed STDIO (not executable in this build)"
            }
            tvStatus.text = when (state.status) {
                McpServerStatus.CONNECTED -> "Connected"
                McpServerStatus.CONNECTING -> "Connecting"
                McpServerStatus.DISABLED -> "Disabled"
                McpServerStatus.ERROR -> "Error"
                McpServerStatus.DISCONNECTED -> "Disconnected"
            }

            val detailParts = mutableListOf<String>()
            detailParts.add("Transport: ${def.transport}")
            detailParts.add("Tools discovered: ${state.lastToolCount}")
            if (def.auth.type == com.jarvis.assistant.plugin.mcp.McpAuthType.OAUTH) {
                oauthStatusText(def)?.let { detailParts.add("Auth: $it") }
            }
            if (!state.lastError.isNullOrBlank() && state.status == McpServerStatus.ERROR) {
                detailParts.add("Last error: ${state.lastError}")
            }
            tvDetails.text = detailParts.joinToString(" • ")

            btnManage.setOnClickListener { onManage(state) }
            btnConnect.text = when (state.status) {
                McpServerStatus.CONNECTED -> "Reconnect"
                McpServerStatus.CONNECTING -> "Connecting..."
                else -> "Connect"
            }
            btnConnect.isEnabled = state.status != McpServerStatus.CONNECTING && def.enabled
            btnConnect.setOnClickListener { onConnect(state) }
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<McpServerState>() {
            override fun areItemsTheSame(oldItem: McpServerState, newItem: McpServerState): Boolean =
                oldItem.definition.id == newItem.definition.id

            override fun areContentsTheSame(oldItem: McpServerState, newItem: McpServerState): Boolean =
                oldItem == newItem
        }
    }
}
