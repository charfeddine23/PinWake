package com.example.ui.common

import android.content.Context
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.LayoutInflater
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.example.R
import com.example.databinding.DialogLollipopPinActionsBinding
import com.example.util.CircleAlarmPreferences
import com.example.util.PlaceIconCatalog
import com.example.util.TransitionHelper
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import java.util.Locale

data class LollipopPinDraft(
    val title: String,
    val address: String,
    val latitude: Double,
    val longitude: Double,
    val note: String,
    val customListName: String,
    val customIconKey: String
)

class LollipopPinActionSheet(
    private val context: Context,
    private val latitude: Double,
    private val longitude: Double,
    private val initialTitle: String,
    private val initialAddress: String,
    private val onActivateCircleAlarm: (LollipopPinDraft) -> Unit,
    private val onSaveAndNavigate: (LollipopPinDraft) -> Unit,
    private val onSaveToListOnly: (LollipopPinDraft) -> Unit,
    private val onDismissPin: () -> Unit
) {
    fun show(): BottomSheetDialog {
        val binding = DialogLollipopPinActionsBinding.inflate(LayoutInflater.from(context))
        val dialog = BottomSheetDialog(context)
        dialog.setContentView(binding.root)
        TransitionHelper.configureBottomSheetDialog(dialog)
        var actionConsumed = false

        val cleanCoords = String.format(Locale.US, "%.5f, %.5f", latitude, longitude)
        binding.tvLollipopCoords.text = cleanCoords
        val resolvedAddr = initialAddress.trim().ifBlank {
            context.getString(R.string.map_unknown_address, latitude, longitude)
        }
        binding.tvLollipopAddress.text = resolvedAddr
        if (initialTitle.isNotBlank()) {
            binding.etLollipopName.setText(initialTitle)
        } else {
            binding.etLollipopName.setText(resolvedAddr.substringBefore(',').take(36))
        }

        val listOptions = linkedSetOf(
            context.getString(R.string.lollipop_list_default),
            context.getString(R.string.lollipop_list_trips),
            context.getString(R.string.lollipop_list_food),
            context.getString(R.string.lollipop_list_shopping)
        )
        listOptions.addAll(CircleAlarmPreferences.getCustomListNames(context))

        var selectedListName = listOptions.first()
        var selectedIconKey = "pin"

        val density = context.resources.displayMetrics.density
        val activeBlue = ContextCompat.getColor(context, R.color.uber_blue)
        val inactiveText = ContextCompat.getColor(context, R.color.text_secondary)

        fun renderHeaderIcon() {
            val opt = PlaceIconCatalog.optionForKey(selectedIconKey) ?: PlaceIconCatalog.options.first()
            binding.ivLollipopSelectedIcon.setImageResource(opt.drawableRes)
            binding.ivLollipopSelectedIcon.imageTintList = ColorStateList.valueOf(
                ContextCompat.getColor(context, opt.tintColorRes)
            )
        }

        fun renderListChips() {
            binding.rowLollipopListChips.removeAllViews()
            listOptions.forEach { name ->
                val isSelected = name.equals(selectedListName, ignoreCase = true)
                val chip = TextView(context).apply {
                    text = name
                    textSize = 12f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    gravity = Gravity.CENTER
                    minHeight = (48f * density).toInt()
                    setPadding((14f * density).toInt(), 0, (14f * density).toInt(), 0)
                    setBackgroundResource(
                        if (isSelected) R.drawable.bg_badge_cyan else R.drawable.bg_luxury_glass_pill
                    )
                    setTextColor(if (isSelected) activeBlue else inactiveText)
                    val lp = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        (48f * density).toInt()
                    ).apply { marginEnd = (8f * density).toInt() }
                    layoutParams = lp
                    setOnClickListener {
                        selectedListName = name
                        renderListChips()
                    }
                }
                binding.rowLollipopListChips.addView(chip)
            }

            // + New List chip
            val newChip = TextView(context).apply {
                text = context.getString(R.string.lollipop_list_new)
                textSize = 12f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                gravity = Gravity.CENTER
                minHeight = (48f * density).toInt()
                setPadding((14f * density).toInt(), 0, (14f * density).toInt(), 0)
                setBackgroundResource(R.drawable.bg_luxury_glass_pill)
                setTextColor(activeBlue)
                setOnClickListener {
                    promptNewListName { created ->
                        listOptions.add(created)
                        selectedListName = created
                        renderListChips()
                    }
                }
            }
            binding.rowLollipopListChips.addView(newChip)
        }

        fun renderIconRow() {
            binding.rowLollipopIcons.removeAllViews()
            PlaceIconCatalog.options.forEach { opt ->
                val isSelected = opt.key == selectedIconKey
                val itemBox = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    minimumWidth = (56f * density).toInt()
                    minimumHeight = (56f * density).toInt()
                    setPadding((8f * density).toInt(), (6f * density).toInt(), (8f * density).toInt(), (6f * density).toInt())
                    setBackgroundResource(
                        if (isSelected) R.drawable.bg_badge_cyan else R.drawable.bg_luxury_glass_pill
                    )
                    contentDescription = context.getString(opt.labelRes)
                    isClickable = true
                    isFocusable = true
                    val lp = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginEnd = (8f * density).toInt() }
                    layoutParams = lp
                }
                val iconView = ImageView(context).apply {
                    val iconSize = (22f * density).toInt()
                    layoutParams = LinearLayout.LayoutParams(iconSize, iconSize)
                    setImageResource(opt.drawableRes)
                    imageTintList = ColorStateList.valueOf(ContextCompat.getColor(context, opt.tintColorRes))
                    importantForAccessibility = ImageView.IMPORTANT_FOR_ACCESSIBILITY_NO
                }
                val labelView = TextView(context).apply {
                    text = context.getString(opt.labelRes)
                    textSize = 10f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setTextColor(if (isSelected) activeBlue else inactiveText)
                    val lp = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = (3f * density).toInt() }
                    layoutParams = lp
                }
                itemBox.addView(iconView)
                itemBox.addView(labelView)
                itemBox.setOnClickListener {
                    selectedIconKey = opt.key
                    renderHeaderIcon()
                    renderIconRow()
                }
                binding.rowLollipopIcons.addView(itemBox)
            }
        }

        fun buildDraft(): LollipopPinDraft {
            val title = binding.etLollipopName.text?.toString()?.trim()?.ifBlank {
                resolvedAddr.substringBefore(',').take(36)
            } ?: context.getString(R.string.lollipop_sheet_title)
            val note = binding.etLollipopNote.text?.toString()?.trim().orEmpty()
            val cleanList = if (CircleAlarmPreferences.isBuiltInDefaultListName(context, selectedListName)) {
                selectedListName.trim()
            } else {
                CircleAlarmPreferences.addCustomListName(context, selectedListName)
                    .ifBlank { selectedListName.trim() }
            }
            return LollipopPinDraft(
                title = title,
                address = resolvedAddr,
                latitude = latitude,
                longitude = longitude,
                note = note,
                customListName = cleanList,
                customIconKey = selectedIconKey
            )
        }

        listOf(
            binding.btnLollipopDismiss,
            binding.btnLollipopCircleAlarm,
            binding.btnLollipopSaveOnly,
            binding.btnLollipopSaveNavigate
        ).forEach { TransitionHelper.attachLuxuryPressFeedback(it) }

        binding.btnLollipopDismiss.setOnClickListener {
            actionConsumed = true
            dialog.dismiss()
            onDismissPin()
        }

        binding.btnLollipopCircleAlarm.setOnClickListener {
            actionConsumed = true
            val draft = buildDraft()
            dialog.dismiss()
            onActivateCircleAlarm(draft)
        }

        binding.btnLollipopSaveOnly.setOnClickListener {
            actionConsumed = true
            val draft = buildDraft()
            dialog.dismiss()
            onSaveToListOnly(draft)
        }

        binding.btnLollipopSaveNavigate.setOnClickListener {
            actionConsumed = true
            val draft = buildDraft()
            dialog.dismiss()
            onSaveAndNavigate(draft)
        }

        dialog.setOnDismissListener {
            if (!actionConsumed) {
                onDismissPin()
            }
        }

        renderHeaderIcon()
        renderListChips()
        renderIconRow()
        dialog.show()
        return dialog
    }

    private fun promptNewListName(onCreated: (String) -> Unit) {
        val container = LinearLayout(context).apply {
            val pad = (20f * context.resources.displayMetrics.density).toInt()
            setPadding(pad, pad / 2, pad, 0)
        }
        val input = TextInputEditText(context).apply {
            hint = context.getString(R.string.lollipop_new_list_hint)
            maxLines = 1
        }
        container.addView(
            input,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        )
        MaterialAlertDialogBuilder(context)
            .setTitle(R.string.lollipop_new_list_dialog_title)
            .setView(container)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.quick_assign_save) { _, _ ->
                val raw = input.text?.toString()?.trim().orEmpty()
                if (raw.isNotEmpty()) {
                    val saved = CircleAlarmPreferences.addCustomListName(context, raw)
                    if (saved.isNotEmpty()) onCreated(saved)
                }
            }
            .show()
    }
}
