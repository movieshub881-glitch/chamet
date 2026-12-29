package com.chamet.autologger.ui

import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.chamet.autologger.R
import com.chamet.autologger.ai.cloud.AiProvider
import com.chamet.autologger.ai.cloud.FetchedAiModel
import com.chamet.autologger.databinding.BottomSheetModelPickerBinding
import com.chamet.autologger.databinding.ItemModelPickerBinding
import com.google.android.material.bottomsheet.BottomSheetDialog
import java.util.Locale

class ModelPickerBottomSheet(
    private val context: Context,
    private val provider: AiProvider,
    private var allModels: List<FetchedAiModel>,
    private val currentSelectedId: String,
    private val onRefreshRequested: (onUpdated: (List<FetchedAiModel>, String) -> Unit) -> Unit,
    private val onModelPicked: (FetchedAiModel) -> Unit
) {

    private var filteredModels: List<FetchedAiModel> = allModels
    private lateinit var dialog: BottomSheetDialog
    private lateinit var binding: BottomSheetModelPickerBinding
    private lateinit var adapter: ModelAdapter

    fun show() {
        dialog = BottomSheetDialog(context)
        binding = BottomSheetModelPickerBinding.inflate(LayoutInflater.from(context))
        dialog.setContentView(binding.root)

        binding.txtSheetProviderTitle.text = "${provider.badgeName} Available Models"
        adapter = ModelAdapter { picked ->
            onModelPicked(picked)
            dialog.dismiss()
        }
        binding.recyclerModels.layoutManager = LinearLayoutManager(context)
        binding.recyclerModels.adapter = adapter

        binding.editSheetSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                applyFilter(s?.toString().orEmpty())
            }
        })

        binding.btnSheetRefreshModels.setOnClickListener {
            binding.btnSheetRefreshModels.isEnabled = false
            binding.txtSheetModelCount.text = "Fetching live models from ${provider.badgeName}..."
            onRefreshRequested { freshList, statusMsg ->
                if (!dialog.isShowing) return@onRefreshRequested
                binding.btnSheetRefreshModels.isEnabled = true
                allModels = freshList
                applyFilter(binding.editSheetSearch.text?.toString().orEmpty())
                if (statusMsg.isNotBlank()) {
                    binding.txtSheetModelCount.text = statusMsg
                }
            }
        }

        applyFilter("")
        dialog.show()
    }

    private fun applyFilter(query: String) {
        val q = query.trim().lowercase(Locale.US)
        filteredModels = if (q.isEmpty()) {
            allModels
        } else {
            allModels.filter { model ->
                model.id.lowercase(Locale.US).contains(q) ||
                    model.displayName.lowercase(Locale.US).contains(q) ||
                    model.badges.any { it.lowercase(Locale.US).contains(q) }
            }
        }
        adapter.submit(filteredModels, currentSelectedId)
        val total = allModels.size
        val shown = filteredModels.size
        binding.txtSheetModelCount.text = if (q.isEmpty()) {
            "$total model${if (total == 1) "" else "s"} ready (tap to select)"
        } else {
            "Showing $shown of $total model(s)"
        }
        binding.txtSheetEmpty.visibility = if (filteredModels.isEmpty()) View.VISIBLE else View.GONE
        binding.recyclerModels.visibility = if (filteredModels.isEmpty()) View.GONE else View.VISIBLE
    }

    private inner class ModelAdapter(
        private val onClick: (FetchedAiModel) -> Unit
    ) : RecyclerView.Adapter<ModelAdapter.VH>() {

        private var items: List<FetchedAiModel> = emptyList()
        private var selectedId: String = ""

        fun submit(newItems: List<FetchedAiModel>, activeId: String) {
            items = newItems
            selectedId = activeId
            notifyDataSetChanged()
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val rowBinding = ItemModelPickerBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
            return VH(rowBinding)
        }

        override fun onBindViewHolder(holder: VH, position: Int) {
            holder.bind(items[position], selectedId)
        }

        override fun getItemCount(): Int = items.size

        inner class VH(private val b: ItemModelPickerBinding) : RecyclerView.ViewHolder(b.root) {
            fun bind(item: FetchedAiModel, activeId: String) {
                b.txtModelItemId.text = item.id
                val showSubtitle = !item.displayName.equals(item.id, ignoreCase = true)
                b.txtModelItemName.visibility = if (showSubtitle) View.VISIBLE else View.GONE
                b.txtModelItemName.text = item.displayName

                val isSelected = item.id.equals(activeId.trim(), ignoreCase = true)
                b.txtModelItemSelected.visibility = if (isSelected) View.VISIBLE else View.GONE

                b.badgesContainer.removeAllViews()
                val ctx = b.root.context
                val density = ctx.resources.displayMetrics.density
                val hPad = (6 * density).toInt()
                val vPad = (2 * density).toInt()
                val marginEnd = (6 * density).toInt()

                item.badges.forEach { badge ->
                    val pill = TextView(ctx).apply {
                        text = badge
                        textSize = 10f
                        setTypeface(typeface, android.graphics.Typeface.BOLD)
                        setPadding(hPad, vPad, hPad, vPad)
                        val colorRes = when (badge) {
                            "Recommended" -> R.color.accent_cyan
                            "Free" -> R.color.accent_emerald
                            "Vision" -> R.color.accent_violet
                            "Fast" -> R.color.accent_amber
                            else -> R.color.text_secondary
                        }
                        setTextColor(ContextCompat.getColor(ctx, colorRes))
                        setBackgroundColor(ContextCompat.getColor(ctx, R.color.bg_surface))
                    }
                    val lp = ViewGroup.MarginLayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        setMargins(0, 0, marginEnd, 0)
                    }
                    b.badgesContainer.addView(pill, lp)
                }

                b.root.setOnClickListener { onClick(item) }
            }
        }
    }
}
