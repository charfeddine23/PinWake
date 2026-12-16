package com.example.ui.nav

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.example.R
import com.example.databinding.ItemNavStepBinding
import com.example.util.DistanceFormatter
import com.example.util.InAppNavigationEngine
import com.example.util.ManeuverIconType
import com.example.util.NavStep

class NavStepsAdapter : RecyclerView.Adapter<NavStepsAdapter.StepViewHolder>() {

    private var steps: List<NavStep> = emptyList()
    private var destinationTitle: String = ""

    fun submitSteps(newSteps: List<NavStep>, destinationTitle: String) {
        val oldSteps = this.steps
        val oldTitle = this.destinationTitle
        val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = oldSteps.size

            override fun getNewListSize(): Int = newSteps.size

            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                val oldItem = oldSteps[oldItemPosition]
                val newItem = newSteps[newItemPosition]
                return oldItem.index == newItem.index &&
                    oldItem.iconType == newItem.iconType &&
                    oldItem.streetName == newItem.streetName &&
                    oldItem.type == newItem.type
            }

            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean {
                val oldItem = oldSteps[oldItemPosition]
                val newItem = newSteps[newItemPosition]
                return oldItem == newItem &&
                    (oldItem.iconType != ManeuverIconType.ARRIVE || oldTitle == destinationTitle)
            }
        })
        this.steps = newSteps
        this.destinationTitle = destinationTitle
        diff.dispatchUpdatesTo(this)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): StepViewHolder {
        val binding = ItemNavStepBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return StepViewHolder(binding)
    }

    override fun onBindViewHolder(holder: StepViewHolder, position: Int) {
        holder.bind(steps[position], destinationTitle)
    }

    override fun getItemCount(): Int = steps.size

    class StepViewHolder(
        private val binding: ItemNavStepBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(step: NavStep, destinationTitle: String) {
            val ctx = binding.root.context
            binding.ivStepIcon.setImageResource(iconResFor(step.iconType))
            binding.tvStepInstruction.text = InAppNavigationEngine.formatInstruction(
                context = ctx,
                step = step,
                destinationTitle = destinationTitle
            )
            binding.tvStepDistance.text = if (step.iconType == ManeuverIconType.ARRIVE) {
                ctx.getString(R.string.nav_stat_arrival)
            } else {
                DistanceFormatter.formatCompactDistance(ctx, step.distanceMeters.toFloat())
            }
        }

        private fun iconResFor(iconType: ManeuverIconType): Int = when (iconType) {
            ManeuverIconType.STRAIGHT -> R.drawable.ic_turn_straight
            ManeuverIconType.SLIGHT_LEFT -> R.drawable.ic_turn_slight_left
            ManeuverIconType.LEFT -> R.drawable.ic_turn_left
            ManeuverIconType.SHARP_LEFT -> R.drawable.ic_turn_sharp_left
            ManeuverIconType.SLIGHT_RIGHT -> R.drawable.ic_turn_slight_right
            ManeuverIconType.RIGHT -> R.drawable.ic_turn_right
            ManeuverIconType.SHARP_RIGHT -> R.drawable.ic_turn_sharp_right
            ManeuverIconType.UTURN -> R.drawable.ic_turn_uturn
            ManeuverIconType.ROUNDABOUT -> R.drawable.ic_roundabout
            ManeuverIconType.ARRIVE -> R.drawable.ic_flag_destination
        }
    }
}
