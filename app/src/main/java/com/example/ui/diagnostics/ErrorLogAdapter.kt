package com.example.ui.diagnostics

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.R
import com.example.databinding.ItemDiagnosticEntryBinding
import com.example.util.diagnostics.AppErrorLogger
import com.example.util.diagnostics.DiagnosticEntry
import com.example.util.diagnostics.DiagnosticSeverity

class ErrorLogAdapter(
    private val onCopyEntry: (DiagnosticEntry) -> Unit
) : ListAdapter<DiagnosticEntry, ErrorLogAdapter.EntryViewHolder>(DiffCallback) {

    private val expandedIds = HashSet<String>()

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): EntryViewHolder {
        val binding = ItemDiagnosticEntryBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return EntryViewHolder(binding)
    }

    override fun onBindViewHolder(holder: EntryViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class EntryViewHolder(
        private val binding: ItemDiagnosticEntryBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(entry: DiagnosticEntry) {
            val ctx = binding.root.context
            val isExpanded = expandedIds.contains(entry.id)

            binding.tvEntryTag.text = "${entry.tag} · ${entry.screen}"
            binding.tvEntryMessage.text = entry.message
            binding.tvEntryTime.text = AppErrorLogger.formatTimeFull(entry.timestampMs)

            when (entry.severity) {
                DiagnosticSeverity.CRASH -> {
                    binding.tvEntrySeverityBadge.setText(R.string.diag_sev_crash)
                    binding.tvEntrySeverityBadge.setBackgroundResource(R.drawable.bg_badge_rose)
                    binding.tvEntrySeverityBadge.setTextColor(ContextCompat.getColor(ctx, R.color.uber_red))
                }
                DiagnosticSeverity.FREEZE -> {
                    binding.tvEntrySeverityBadge.setText(R.string.diag_sev_freeze)
                    binding.tvEntrySeverityBadge.setBackgroundResource(R.drawable.bg_badge_amber)
                    binding.tvEntrySeverityBadge.setTextColor(ContextCompat.getColor(ctx, R.color.uber_amber_ink))
                }
                DiagnosticSeverity.EXIT -> {
                    binding.tvEntrySeverityBadge.setText(R.string.diag_sev_exit)
                    binding.tvEntrySeverityBadge.setBackgroundResource(R.drawable.bg_badge_rose)
                    binding.tvEntrySeverityBadge.setTextColor(ContextCompat.getColor(ctx, R.color.uber_red))
                }
                DiagnosticSeverity.ERROR -> {
                    binding.tvEntrySeverityBadge.setText(R.string.diag_sev_error)
                    binding.tvEntrySeverityBadge.setBackgroundResource(R.drawable.bg_badge_amber)
                    binding.tvEntrySeverityBadge.setTextColor(ContextCompat.getColor(ctx, R.color.uber_amber_ink))
                }
                DiagnosticSeverity.EVENT -> {
                    binding.tvEntrySeverityBadge.setText(R.string.diag_sev_event)
                    binding.tvEntrySeverityBadge.setBackgroundResource(R.drawable.bg_badge_cyan)
                    binding.tvEntrySeverityBadge.setTextColor(ContextCompat.getColor(ctx, R.color.uber_blue))
                }
            }

            val hasDetails = entry.details.isNotBlank()
            binding.tvEntryExpandHint.visibility = if (hasDetails) View.VISIBLE else View.GONE
            binding.tvEntryExpandHint.setText(
                if (isExpanded) R.string.diag_tap_to_collapse else R.string.diag_tap_to_expand
            )
            binding.scrollEntryDetails.visibility =
                if (hasDetails && isExpanded) View.VISIBLE else View.GONE
            if (hasDetails && isExpanded) {
                binding.tvEntryDetails.text = entry.details
            }

            binding.cardDiagnosticEntry.setOnClickListener {
                if (!hasDetails) return@setOnClickListener
                if (!expandedIds.add(entry.id)) {
                    expandedIds.remove(entry.id)
                }
                val pos = bindingAdapterPosition
                if (pos != RecyclerView.NO_POSITION) {
                    notifyItemChanged(pos)
                }
            }

            binding.btnEntryCopy.setOnClickListener {
                onCopyEntry(entry)
            }
        }
    }

    private companion object DiffCallback : DiffUtil.ItemCallback<DiagnosticEntry>() {
        override fun areItemsTheSame(oldItem: DiagnosticEntry, newItem: DiagnosticEntry): Boolean {
            return oldItem.id == newItem.id
        }

        override fun areContentsTheSame(oldItem: DiagnosticEntry, newItem: DiagnosticEntry): Boolean {
            return oldItem == newItem
        }
    }
}
