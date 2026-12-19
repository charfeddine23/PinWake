package com.example.ui.dashboard

import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.ValueAnimator
import android.content.res.ColorStateList
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.DecelerateInterpolator
import androidx.core.content.ContextCompat
import androidx.core.widget.ImageViewCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.example.R
import com.example.data.local.entity.FavoriteCategory
import com.example.data.local.entity.GeoAlarmEntity
import com.example.databinding.ItemAlarmCardBinding
import com.example.util.DistanceFormatter
import com.example.util.PlaceIconCatalog
import com.example.util.TransitionHelper
import java.util.Locale

class AlarmAdapter(
    private val onToggleActive: (GeoAlarmEntity, Boolean) -> Unit = { _, _ -> },
    private val onEditClick: (GeoAlarmEntity) -> Unit,
    private val onNavigateClick: (GeoAlarmEntity) -> Unit,
    private val onMoreClick: (View, GeoAlarmEntity) -> Unit
) : ListAdapter<GeoAlarmEntity, AlarmAdapter.AlarmViewHolder>(AlarmDiffCallback) {

    private val seenAlarmIds = mutableSetOf<Long>()
    private val baselineDistancesMeters = mutableMapOf<Long, Float>()
    private var circleAlarmIds: Set<Long> = emptySet()

    fun updateCircleAlarmIds(ids: Set<Long>) {
        if (circleAlarmIds == ids) return
        circleAlarmIds = ids
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): AlarmViewHolder {
        val binding = ItemAlarmCardBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return AlarmViewHolder(binding)
    }

    override fun onBindViewHolder(holder: AlarmViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    override fun onViewRecycled(holder: AlarmViewHolder) {
        holder.stopActiveEffects()
        super.onViewRecycled(holder)
    }

    override fun onViewDetachedFromWindow(holder: AlarmViewHolder) {
        holder.stopActiveEffects()
        super.onViewDetachedFromWindow(holder)
    }

    inner class AlarmViewHolder(
        private val binding: ItemAlarmCardBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        private var radarPulseAnimator: AnimatorSet? = null
        private var dotPulseAnimator: ObjectAnimator? = null

        init {
            TransitionHelper.attachLuxuryPressFeedback(binding.cardAlarmRoot)
            TransitionHelper.attachLuxuryPressFeedback(binding.btnToggleAlarmActive)
            TransitionHelper.attachLuxuryPressFeedback(binding.btnEditAlarm)
            TransitionHelper.attachLuxuryPressFeedback(binding.btnNavigateAlarm)
            TransitionHelper.attachLuxuryPressFeedback(binding.btnAlarmMore)
        }

        fun bind(item: GeoAlarmEntity) {
            val ctx = binding.root.context
            val density = ctx.resources.displayMetrics.density
            val isCircleAlarm = circleAlarmIds.contains(item.id)

            binding.cardAlarmRoot.animate().cancel()
            binding.cardAlarmRoot.setBackgroundResource(
                if (item.isActive) R.drawable.bg_alarm_card_luxury_active
                else R.drawable.bg_alarm_card_luxury
            )
            binding.cardAlarmRoot.elevation = if (item.isActive) 4f * density else 1f * density

            binding.tvAlarmName.text = item.title
            binding.tvAlarmAddress.text = item.address

            val cleanListName = item.customListName.trim()
            if (cleanListName.isNotEmpty()) {
                binding.tvAlarmListBadge.visibility = View.VISIBLE
                binding.tvAlarmListBadge.text = ctx.getString(R.string.alarm_saved_list_badge, cleanListName)
            } else {
                binding.tvAlarmListBadge.visibility = View.GONE
            }

            val cleanNote = item.note.trim()
            if (cleanNote.isNotEmpty()) {
                binding.tvAlarmNote.visibility = View.VISIBLE
                binding.tvAlarmNote.text = ctx.getString(R.string.alarm_note_prefix, cleanNote)
            } else {
                binding.tvAlarmNote.visibility = View.GONE
            }

            val iconSpec = PlaceIconCatalog.resolveForAlarm(item)
            binding.ivCategoryIcon.setImageResource(iconSpec.drawableRes)
            val iconTintColor = ContextCompat.getColor(ctx, iconSpec.tintColorRes)
            ImageViewCompat.setImageTintList(
                binding.ivCategoryIcon,
                ColorStateList.valueOf(iconTintColor)
            )

            val categoryLabel = if (isCircleAlarm) {
                ctx.getString(R.string.alarm_circle_badge)
            } else {
                when (item.favoriteCategory) {
                    FavoriteCategory.HOME -> ctx.getString(R.string.fav_home)
                    FavoriteCategory.WORK -> ctx.getString(R.string.fav_work)
                    FavoriteCategory.STATION -> ctx.getString(R.string.fav_station)
                    FavoriteCategory.CUSTOM -> ctx.getString(R.string.fav_custom)
                    FavoriteCategory.NONE -> ctx.getString(R.string.alarm_category_default)
                }
            }
            val statusLabel = if (item.isActive) {
                ctx.getString(R.string.alarm_card_armed)
            } else {
                ctx.getString(R.string.alarm_saved_status)
            }
            binding.tvAlarmCategoryEyebrow.text = ctx.getString(
                R.string.alarm_eyebrow_format,
                categoryLabel.uppercase(Locale.getDefault()),
                statusLabel.uppercase(Locale.getDefault())
            )

            binding.tvRadiusBadge.text = DistanceFormatter.formatRadiusBadge(ctx, item.radiusMeters)

            val toneTitle = item.ringtoneTitle?.trim()
            if (!toneTitle.isNullOrBlank()) {
                binding.tvRingtoneBadge.visibility = View.VISIBLE
                binding.tvRingtoneBadge.text = ctx.getString(R.string.ringtone_badge_format, toneTitle)
            } else {
                binding.tvRingtoneBadge.visibility = View.GONE
            }

            binding.badgeVibrateOn.visibility =
                if (item.vibrateEnabled) View.VISIBLE else View.GONE

            if (item.isActive) {
                val disableColor = ContextCompat.getColor(ctx, R.color.uber_red)
                binding.btnToggleAlarmActive.setBackgroundResource(R.drawable.bg_badge_rose)
                binding.ivToggleAlarmIcon.setImageResource(R.drawable.ic_close)
                ImageViewCompat.setImageTintList(
                    binding.ivToggleAlarmIcon,
                    ColorStateList.valueOf(disableColor)
                )
                binding.tvToggleAlarmLabel.setText(R.string.action_disable_alarm)
                binding.tvToggleAlarmLabel.setTextColor(disableColor)
                binding.btnToggleAlarmActive.contentDescription =
                    ctx.getString(R.string.action_disable_alarm)

                val dist = item.lastDistanceMeters
                val insideZone = dist != null && dist <= item.radiusMeters
                if (insideZone) {
                    binding.tvDistanceBadge.setBackgroundResource(R.drawable.bg_badge_emerald)
                    binding.tvDistanceBadge.setTextColor(
                        ContextCompat.getColor(ctx, R.color.uber_green)
                    )
                    binding.tvDistanceBadge.text = ctx.getString(R.string.badge_inside_zone)
                } else {
                    binding.tvDistanceBadge.setBackgroundResource(R.drawable.bg_badge_cyan)
                    binding.tvDistanceBadge.setTextColor(
                        ContextCompat.getColor(ctx, R.color.uber_blue)
                    )
                    binding.tvDistanceBadge.text = DistanceFormatter.formatDistanceBadge(ctx, dist)
                }

                // Live proximity progress bar
                val progress = if (dist != null) {
                    val prevMax = baselineDistancesMeters[item.id] ?: dist
                    val baseline = maxOf(prevMax, dist, (item.radiusMeters * 3).toFloat())
                    baselineDistancesMeters[item.id] = baseline
                    val denom = (baseline - item.radiusMeters).coerceAtLeast(100f)
                    val remaining = (dist - item.radiusMeters).coerceAtLeast(0f)
                    (100f * (1f - (remaining / denom))).toInt().coerceIn(8, 100)
                } else {
                    8
                }
                binding.progressAlarmProximity.visibility = View.VISIBLE
                if (binding.progressAlarmProximity.progress != progress) {
                    binding.progressAlarmProximity.setProgressCompat(progress, false)
                }

                binding.dotAlarmStatus.setBackgroundResource(R.drawable.bg_badge_cyan)
                binding.tvAlarmCategoryEyebrow.setTextColor(
                    ContextCompat.getColor(ctx, R.color.uber_blue)
                )
                startActiveEffects()
            } else {
                val enableColor = ContextCompat.getColor(ctx, R.color.text_primary)
                binding.btnToggleAlarmActive.setBackgroundResource(R.drawable.bg_luxury_glass_pill)
                binding.ivToggleAlarmIcon.setImageResource(R.drawable.ic_alarm_bell)
                ImageViewCompat.setImageTintList(
                    binding.ivToggleAlarmIcon,
                    ColorStateList.valueOf(enableColor)
                )
                binding.tvToggleAlarmLabel.setText(R.string.action_enable_alarm)
                binding.tvToggleAlarmLabel.setTextColor(enableColor)
                binding.btnToggleAlarmActive.contentDescription =
                    ctx.getString(R.string.action_enable_alarm)

                baselineDistancesMeters.remove(item.id)
                binding.progressAlarmProximity.visibility = View.GONE
                binding.tvDistanceBadge.setBackgroundResource(R.drawable.bg_liquid_glass_pill)
                binding.tvDistanceBadge.setTextColor(
                    ContextCompat.getColor(ctx, R.color.text_secondary)
                )
                binding.tvDistanceBadge.text = ctx.getString(R.string.alarm_saved_status)
                binding.dotAlarmStatus.setBackgroundResource(R.drawable.bg_liquid_glass_pill)
                binding.tvAlarmCategoryEyebrow.setTextColor(
                    ContextCompat.getColor(ctx, R.color.text_secondary)
                )
                stopActiveEffects()
            }

            binding.btnToggleAlarmActive.setOnClickListener {
                onToggleActive(item, !item.isActive)
            }
            binding.btnEditAlarm.setOnClickListener { onEditClick(item) }
            binding.btnNavigateAlarm.setOnClickListener { onNavigateClick(item) }
            binding.btnAlarmMore.setOnClickListener { anchor -> onMoreClick(anchor, item) }
            binding.cardAlarmRoot.setOnClickListener { onEditClick(item) }

            if (seenAlarmIds.add(item.id)) {
                binding.cardAlarmRoot.alpha = 0f
                binding.cardAlarmRoot.translationY = 12f * density
                binding.cardAlarmRoot.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(180L)
                    .setInterpolator(DecelerateInterpolator())
                    .start()
            } else {
                binding.cardAlarmRoot.alpha = 1f
                binding.cardAlarmRoot.translationY = 0f
            }
        }

        private fun startActiveEffects() {
            if (radarPulseAnimator?.isRunning == true) return
            stopActiveEffects()

            binding.viewRadarHalo.visibility = View.VISIBLE
            binding.viewRadarHalo.scaleX = 0.92f
            binding.viewRadarHalo.scaleY = 0.92f
            binding.viewRadarHalo.alpha = 0.72f

            val scaleX = ObjectAnimator.ofFloat(binding.viewRadarHalo, View.SCALE_X, 0.92f, 1.32f).apply {
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.RESTART
                duration = 1600L
            }
            val scaleY = ObjectAnimator.ofFloat(binding.viewRadarHalo, View.SCALE_Y, 0.92f, 1.32f).apply {
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.RESTART
                duration = 1600L
            }
            val fadeOut = ObjectAnimator.ofFloat(binding.viewRadarHalo, View.ALPHA, 0.72f, 0f).apply {
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.RESTART
                duration = 1600L
            }

            radarPulseAnimator = AnimatorSet().apply {
                interpolator = AccelerateDecelerateInterpolator()
                playTogether(scaleX, scaleY, fadeOut)
                start()
            }

            dotPulseAnimator = ObjectAnimator.ofFloat(binding.dotAlarmStatus, View.ALPHA, 1f, 0.35f).apply {
                repeatCount = ValueAnimator.INFINITE
                repeatMode = ValueAnimator.REVERSE
                duration = 950L
                start()
            }
        }

        fun stopActiveEffects() {
            binding.cardAlarmRoot.animate().cancel()
            radarPulseAnimator?.cancel()
            radarPulseAnimator = null
            dotPulseAnimator?.cancel()
            dotPulseAnimator = null

            binding.viewRadarHalo.visibility = View.GONE
            binding.viewRadarHalo.scaleX = 1f
            binding.viewRadarHalo.scaleY = 1f
            binding.viewRadarHalo.alpha = 0f
            binding.dotAlarmStatus.alpha = 1f
        }
    }

    private object AlarmDiffCallback : DiffUtil.ItemCallback<GeoAlarmEntity>() {
        override fun areItemsTheSame(oldItem: GeoAlarmEntity, newItem: GeoAlarmEntity): Boolean =
            oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: GeoAlarmEntity, newItem: GeoAlarmEntity): Boolean =
            oldItem == newItem
    }
}
