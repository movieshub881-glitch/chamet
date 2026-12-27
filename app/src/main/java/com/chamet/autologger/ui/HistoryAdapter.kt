package com.chamet.autologger.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.chamet.autologger.databinding.ItemRaceRoundBinding
import com.chamet.autologger.domain.model.RaceRound

class HistoryAdapter(
    private val onCopyRow: (RaceRound) -> Unit
) : ListAdapter<RaceRound, HistoryAdapter.ViewHolder>(DIFF_CALLBACK) {

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemRaceRoundBinding.inflate(
            LayoutInflater.from(parent.context),
            parent,
            false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.bind(getItem(position), position + 1)
    }

    inner class ViewHolder(
        private val binding: ItemRaceRoundBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(round: RaceRound, displayNumber: Int) {
            binding.txtItemTrackSlot.text = "#$displayNumber • ${round.trackType.name} Slot ${round.trackSlot}"
            binding.txtItemWinner.text = "WIN: ${round.winner.name}"
            binding.txtItemCopyableLine.text = round.toCopyableText()

            val aiText = if (round.predictedWinner != null && round.predictedWinPercent != null) {
                val hit = if (round.predictedWinner == round.winner) "HIT" else "MISS"
                "AI Pick: ${round.predictedWinner.name} (${String.format("%.1f%%", round.predictedWinPercent)}) • $hit"
            } else {
                "Logged via OCR"
            }
            binding.txtItemAiInfo.text = aiText

            binding.btnItemCopy.setOnClickListener {
                onCopyRow(round)
            }
        }
    }

    companion object {
        private val DIFF_CALLBACK = object : DiffUtil.ItemCallback<RaceRound>() {
            override fun areItemsTheSame(oldItem: RaceRound, newItem: RaceRound): Boolean =
                oldItem.id == newItem.id

            override fun areContentsTheSame(oldItem: RaceRound, newItem: RaceRound): Boolean =
                oldItem == newItem
        }
    }
}
