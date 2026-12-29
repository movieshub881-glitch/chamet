package com.chamet.autologger.ui

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.chamet.autologger.databinding.ItemRaceRoundBinding
import com.chamet.autologger.domain.model.RaceRound
import java.util.Locale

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
        val roundNumber = itemCount - position
        holder.bind(getItem(position), roundNumber)
    }

    inner class ViewHolder(
        private val binding: ItemRaceRoundBinding
    ) : RecyclerView.ViewHolder(binding.root) {

        fun bind(round: RaceRound, roundNumber: Int) {
            binding.txtItemTrackSlot.text =
                "Round #$roundNumber • ${round.trackType.name} Slot ${round.trackSlot}"
            binding.txtItemWinner.text = "WIN: ${round.winner.name} (${round.hitMissStatus})"
            binding.txtItemCopyableLine.text = round.toCopyableText(rowNumber = roundNumber)

            val sigTag = if (round.speedSignal.isNotBlank()) " • ${round.speedSignal}" else ""
            val mixTag = round.segmentPercentagesFormatted().takeIf { it.isNotBlank() }?.let { " | $it" }.orEmpty()
            val aiText = if (round.predictedWinner != null && round.predictedWinPercent != null) {
                val agreePart = if (round.councilAgreement.isNotBlank()) {
                    " [${round.councilAgreement}]"
                } else {
                    ""
                }
                String.format(
                    Locale.US,
                    "Final: %s (%.1f%%)%s • %s%s%s",
                    round.predictedWinner.name,
                    round.predictedWinPercent,
                    agreePart,
                    round.hitMissStatus,
                    sigTag,
                    mixTag
                )
            } else {
                "Logged via OCR$sigTag$mixTag"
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
