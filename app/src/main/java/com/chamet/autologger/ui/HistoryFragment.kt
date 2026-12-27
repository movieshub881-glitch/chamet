package com.chamet.autologger.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.chamet.autologger.ChametAutoLoggerApp
import com.chamet.autologger.databinding.FragmentHistoryBinding
import com.chamet.autologger.domain.model.AiBrainState
import com.chamet.autologger.domain.model.RaceRound
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class HistoryFragment : Fragment() {

    private var _binding: FragmentHistoryBinding? = null
    private val binding get() = _binding!!

    private val app: ChametAutoLoggerApp
        get() = requireActivity().application as ChametAutoLoggerApp

    private var currentRounds: List<RaceRound> = emptyList()
    private var currentBrain: AiBrainState = AiBrainState()
    private lateinit var adapter: HistoryAdapter

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentHistoryBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        adapter = HistoryAdapter { round ->
            copyTextToClipboard("Race Round", round.toCopyableText())
            Toast.makeText(requireContext(), "Copied round record", Toast.LENGTH_SHORT).show()
        }

        binding.recyclerHistory.layoutManager = LinearLayoutManager(requireContext())
        binding.recyclerHistory.adapter = adapter

        binding.switchCardViewMode.setOnCheckedChangeListener { _, _ ->
            renderDisplayMode()
        }

        binding.btnCopyAll.setOnClickListener {
            if (currentRounds.isEmpty()) {
                Toast.makeText(requireContext(), "No records to copy", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val formatted = buildExportText(currentRounds, currentBrain)
            copyTextToClipboard("ChametAutoLogger History", formatted)
            Toast.makeText(
                requireContext(),
                "Copied ${currentRounds.size} round(s) as text",
                Toast.LENGTH_SHORT
            ).show()
        }

        binding.btnClearAll.setOnClickListener {
            if (currentRounds.isEmpty() && currentBrain.evaluatedCount == 0) {
                Snackbar.make(
                    binding.root,
                    "History and AI Brain are already at defaults",
                    Snackbar.LENGTH_SHORT
                ).show()
                return@setOnClickListener
            }
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("Reset AI Brain & Data?")
                .setMessage(
                    "This will permanently delete all ${currentRounds.size} logged race record(s) and reset all 6 learned AI weights back to defaults (40/24/16/8/7/5) with 0 evaluated rounds."
                )
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Reset All") { _, _ ->
                    viewLifecycleOwner.lifecycleScope.launch {
                        withContext(Dispatchers.IO) {
                            app.repository.resetAiBrainAndData()
                        }
                        app.sessionTracker.reset()
                        Toast.makeText(
                            requireContext(),
                            "AI Brain weights and race data reset",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
                .show()
        }

        observeHistoryAndBrain()
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    private fun observeHistoryAndBrain() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(
                    app.repository.observeAllRounds(),
                    app.repository.observeAiBrainState()
                ) { rounds, brain ->
                    rounds to brain
                }.collect { (rounds, brain) ->
                    currentRounds = rounds
                    currentBrain = brain

                    bindBrainWeightsGrid(brain)

                    binding.txtHistoryCount.text = if (rounds.size == 1) {
                        "1 round logged"
                    } else {
                        "${rounds.size} rounds logged"
                    }
                    binding.btnCopyAll.isEnabled = rounds.isNotEmpty()
                    binding.btnClearAll.isEnabled =
                        rounds.isNotEmpty() || brain.evaluatedCount > 0

                    adapter.submitList(rounds)
                    binding.txtPlainTextAll.text = buildExportText(rounds, brain)
                    renderDisplayMode()
                }
            }
        }
    }

    private fun bindBrainWeightsGrid(brain: AiBrainState) {
        binding.txtHistoryBrainSummary.text = String.format(
            Locale.US,
            "Acc: %.1f%% (%d/%d) • Streak: %d",
            brain.accuracyPercent,
            brain.correctCount,
            brain.evaluatedCount,
            brain.currentStreak
        )
        binding.txtWeightExact.text = String.format(Locale.US, "%.1f%%", brain.exactWeight)
        binding.txtWeightSlot.text = String.format(Locale.US, "%.1f%%", brain.slotWeight)
        binding.txtWeightTrack.text = String.format(Locale.US, "%.1f%%", brain.trackWeight)
        binding.txtWeightH2h.text = String.format(Locale.US, "%.1f%%", brain.h2hWeight)
        binding.txtWeightForm.text = String.format(Locale.US, "%.1f%%", brain.formWeight)
        binding.txtWeightPos.text = String.format(Locale.US, "%.1f%%", brain.posWeight)
    }

    private fun renderDisplayMode() {
        if (currentRounds.isEmpty()) {
            binding.emptyHistoryContainer.visibility = View.VISIBLE
            binding.recyclerHistory.visibility = View.GONE
            binding.scrollPlainText.visibility = View.GONE
        } else {
            binding.emptyHistoryContainer.visibility = View.GONE
            val cardMode = binding.switchCardViewMode.isChecked
            binding.recyclerHistory.visibility = if (cardMode) View.VISIBLE else View.GONE
            binding.scrollPlainText.visibility = if (cardMode) View.GONE else View.VISIBLE
        }
    }

    private fun copyTextToClipboard(label: String, text: String) {
        try {
            val clipboard =
                requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
        } catch (_: Throwable) {
        }
    }

    companion object {
        fun buildExportText(rounds: List<RaceRound>, brain: AiBrainState): String {
            return buildString {
                append("=== ChametAutoLogger Export ===\n")
                append(
                    String.format(
                        Locale.US,
                        "Total Rounds: %d | AI Accuracy: %.1f%% (%d/%d) | Streak: %d\n",
                        rounds.size,
                        brain.accuracyPercent,
                        brain.correctCount,
                        brain.evaluatedCount,
                        brain.currentStreak
                    )
                )
                append("Learned Weights: ${brain.toWeightsSummary()}\n")
                append("------------------------------------------------------------\n")
                val total = rounds.size
                rounds.forEachIndexed { index, round ->
                    // Rounds are sorted newest-first; label chronological round numbers (#total .. #1)
                    val roundNum = total - index
                    append(round.toCopyableText(rowNumber = roundNum))
                    append("\n\n")
                }
            }.trimEnd()
        }
    }
}
