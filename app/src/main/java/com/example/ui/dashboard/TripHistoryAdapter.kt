package com.example.ui.dashboard

import android.annotation.SuppressLint
import android.text.format.DateFormat
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.R
import com.example.data.local.entity.TripHistoryEntity
import com.example.data.local.entity.TripOutcome
import com.example.databinding.ItemTripHistoryBinding
import com.example.databinding.ItemTripSectionHeaderBinding
import com.example.util.DistanceFormatter
import java.util.Date

sealed class HistoryListItem {
    data class SectionHeader(@StringRes val titleRes: Int) : HistoryListItem()
    data class TripRow(val trip: TripHistoryEntity) : HistoryListItem()
}

class TripHistoryAdapter(
    private val onReplayClick: (TripHistoryEntity) -> Unit = {},
    private val onMoreClick: (View, TripHistoryEntity) -> Unit = { _, _ -> }
) : ListAdapter<HistoryListItem, RecyclerView.ViewHolder>(DiffCallback) {

    private val seenTripIds = mutableSetOf<Long>()

    override fun getItemViewType(position: Int): Int = when (getItem(position)) {
        is HistoryListItem.SectionHeader -> VIEW_TYPE_HEADER
        is HistoryListItem.TripRow -> VIEW_TYPE_TRIP
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            VIEW_TYPE_HEADER -> SectionHeaderViewHolder(
                ItemTripSectionHeaderBinding.inflate(inflater, parent, false)
            )
            else -> HistoryViewHolder(
                ItemTripHistoryBinding.inflate(inflater, parent, false)
            )
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val item = getItem(position)) {
            is HistoryListItem.SectionHeader -> (holder as SectionHeaderViewHolder).bind(item)
            is HistoryListItem.TripRow -> (holder as HistoryViewHolder).bind(item.trip)
        }
    }

    inner class SectionHeaderViewHolder(
        private val binding: ItemTripSectionHeaderBinding
    ) : RecyclerView.ViewHolder(binding.root) {
        fun bind(header: HistoryListItem.SectionHeader) {
            binding.tvSectionHeader.setText(header.titleRes)
        }
    }

    inner class HistoryViewHolder(
        private val binding: ItemTripHistoryBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        init {
            attachLuxuryPressFeedback(binding.cardHistoryRoot)
            attachLuxuryPressFeedback(binding.btnReplayTrip)
        }

        fun bind(item: TripHistoryEntity) {
            val ctx = binding.root.context
            val density = ctx.resources.displayMetrics.density
            binding.tvHistoryTitle.text = item.alarmTitle
            val timeFormatted = DateFormat.getTimeFormat(ctx).format(Date(item.triggeredAt))
            val dateFormatted = DateFormat.getMediumDateFormat(ctx).format(Date(item.triggeredAt))
            val radiusFormatted = DistanceFormatter.formatRadiusSliderValue(ctx, item.radiusMeters)
            binding.tvHistoryTime.text = ctx.getString(
                R.string.trip_history_meta_format,
                dateFormatted,
                timeFormatted,
                radiusFormatted
            )

            when (item.outcome) {
                TripOutcome.ARRIVED -> {
                    binding.tvHistoryOutcome.setBackgroundResource(R.drawable.bg_badge_emerald)
                    binding.tvHistoryOutcome.setTextColor(
                        ContextCompat.getColor(ctx, R.color.uber_green)
                    )
                    binding.tvHistoryOutcome.setText(R.string.outcome_arrived)
                }
                TripOutcome.SNOOZED -> {
                    binding.tvHistoryOutcome.setBackgroundResource(R.drawable.bg_badge_amber)
                    binding.tvHistoryOutcome.setTextColor(
                        ContextCompat.getColor(ctx, R.color.uber_amber_ink)
                    )
                    binding.tvHistoryOutcome.setText(R.string.outcome_snoozed)
                }
                TripOutcome.CANCELLED -> {
                    binding.tvHistoryOutcome.setBackgroundResource(R.drawable.bg_badge_rose)
                    binding.tvHistoryOutcome.setTextColor(
                        ContextCompat.getColor(ctx, R.color.uber_red)
                    )
                    binding.tvHistoryOutcome.setText(R.string.outcome_cancelled)
                }
            }

            binding.btnReplayTrip.setOnClickListener { onReplayClick(item) }
            binding.cardHistoryRoot.setOnClickListener { onReplayClick(item) }
            binding.btnTripMore.setOnClickListener { anchor -> onMoreClick(anchor, item) }

            if (seenTripIds.add(item.id)) {
                binding.cardHistoryRoot.alpha = 0f
                binding.cardHistoryRoot.translationY = 10f * density
                binding.cardHistoryRoot.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(180L)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            } else {
                binding.cardHistoryRoot.alpha = 1f
                binding.cardHistoryRoot.translationY = 0f
            }
        }

        @SuppressLint("ClickableViewAccessibility")
        private fun attachLuxuryPressFeedback(view: View) {
            view.setOnTouchListener { target, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        target.animate().cancel()
                        target.animate()
                            .scaleX(0.96f)
                            .scaleY(0.96f)
                            .setDuration(80L)
                            .start()
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        target.animate().cancel()
                        target.animate()
                            .scaleX(1f)
                            .scaleY(1f)
                            .setDuration(180L)
                            .setInterpolator(OvershootInterpolator(1.6f))
                            .start()
                    }
                }
                false
            }
        }
    }

    private object DiffCallback : DiffUtil.ItemCallback<HistoryListItem>() {
        override fun areItemsTheSame(
            oldItem: HistoryListItem,
            newItem: HistoryListItem
        ): Boolean = when {
            oldItem is HistoryListItem.SectionHeader && newItem is HistoryListItem.SectionHeader ->
                oldItem.titleRes == newItem.titleRes
            oldItem is HistoryListItem.TripRow && newItem is HistoryListItem.TripRow ->
                oldItem.trip.id == newItem.trip.id
            else -> false
        }

        override fun areContentsTheSame(
            oldItem: HistoryListItem,
            newItem: HistoryListItem
        ): Boolean = oldItem == newItem
    }

    companion object {
        private const val VIEW_TYPE_HEADER = 0
        private const val VIEW_TYPE_TRIP = 1
    }
}
