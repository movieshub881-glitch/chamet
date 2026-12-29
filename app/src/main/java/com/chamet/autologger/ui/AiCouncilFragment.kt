package com.chamet.autologger.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.chamet.autologger.ChametAutoLoggerApp
import com.chamet.autologger.R
import com.chamet.autologger.ai.council.CouncilAnalysisSnapshot
import com.chamet.autologger.ai.council.CouncilConsensusEngine
import com.chamet.autologger.ai.council.LocalModelPrediction
import com.chamet.autologger.databinding.FragmentAiCouncilBinding
import com.chamet.autologger.databinding.ItemCouncilAiCardBinding
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import com.chamet.autologger.service.OverlayStateBus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class AiCouncilFragment : Fragment() {

    private var _binding: FragmentAiCouncilBinding? = null
    private val binding get() = _binding!!

    private val app: ChametAutoLoggerApp
        get() = requireActivity().application as ChametAutoLoggerApp

    private var evalJob: Job? = null
    private var lastManualSnapshot: CouncilAnalysisSnapshot? = null

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentAiCouncilBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setupControls()
        observeLiveOverlayCouncil()
        renderInitialBaselineIfIdle()
    }

    override fun onResume() {
        super.onResume()
        renderBestAvailableSnapshot()
    }

    override fun onDestroyView() {
        evalJob?.cancel()
        _binding = null
        super.onDestroyView()
    }

    private fun setupControls() {
        val ctx = requireContext()
        binding.spinnerCouncilTrack.adapter = ArrayAdapter(
            ctx,
            android.R.layout.simple_spinner_dropdown_item,
            TrackType.entries.map { it.name }
        )
        binding.spinnerCouncilSlot.adapter = ArrayAdapter(
            ctx,
            android.R.layout.simple_spinner_dropdown_item,
            listOf("Slot 1", "Slot 2", "Slot 3")
        )
        val vehicles = VehicleType.entries.map { it.name }
        binding.spinnerCouncilCar1.adapter = ArrayAdapter(
            ctx,
            android.R.layout.simple_spinner_dropdown_item,
            vehicles
        )
        binding.spinnerCouncilCar2.adapter = ArrayAdapter(
            ctx,
            android.R.layout.simple_spinner_dropdown_item,
            vehicles
        )
        binding.spinnerCouncilCar3.adapter = ArrayAdapter(
            ctx,
            android.R.layout.simple_spinner_dropdown_item,
            vehicles
        )

        binding.spinnerCouncilCar1.setSelection(VehicleType.STOCK.ordinal)
        binding.spinnerCouncilCar2.setSelection(VehicleType.CAR.ordinal)
        binding.spinnerCouncilCar3.setSelection(VehicleType.SUV.ordinal)

        binding.btnCouncilOpenApiSettings.setOnClickListener {
            (activity as? MainActivity)?.openTab(R.id.nav_insights)
        }

        binding.btnRunCouncilAll.setOnClickListener {
            runLocalCouncilEvaluation()
        }
    }

    private fun observeLiveOverlayCouncil() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                OverlayStateBus.state.collect { state ->
                    if (state.activeTrack != null && state.activeLineup.size == 3) {
                        val trackPos = state.activeTrack.ordinal
                        if (binding.spinnerCouncilTrack.selectedItemPosition != trackPos) {
                            binding.spinnerCouncilTrack.setSelection(trackPos)
                        }
                        val slotPos = ((state.activeSlot ?: 1) - 1).coerceIn(0, 2)
                        if (binding.spinnerCouncilSlot.selectedItemPosition != slotPos) {
                            binding.spinnerCouncilSlot.setSelection(slotPos)
                        }
                        binding.spinnerCouncilCar1.setSelection(state.activeLineup[0].ordinal)
                        binding.spinnerCouncilCar2.setSelection(state.activeLineup[1].ordinal)
                        binding.spinnerCouncilCar3.setSelection(state.activeLineup[2].ordinal)
                    }
                    renderBestAvailableSnapshot()
                }
            }
        }
    }

    private fun renderInitialBaselineIfIdle() {
        if (OverlayStateBus.state.value.councilSnapshot != null) {
            renderBestAvailableSnapshot()
            return
        }
        runLocalCouncilEvaluation()
    }

    private fun runLocalCouncilEvaluation() {
        val track = TrackType.entries[binding.spinnerCouncilTrack.selectedItemPosition]
        val slot = binding.spinnerCouncilSlot.selectedItemPosition + 1
        val car1 = VehicleType.entries[binding.spinnerCouncilCar1.selectedItemPosition]
        val car2 = VehicleType.entries[binding.spinnerCouncilCar2.selectedItemPosition]
        val car3 = VehicleType.entries[binding.spinnerCouncilCar3.selectedItemPosition]

        val lineup = listOf(car1, car2, car3).distinct()
        if (lineup.size < 3) {
            binding.txtCouncilSummaryVerdict.text =
                "Select 3 distinct vehicles above to run the 11-Model Local AI Council + Stacking Judge."
            return
        }

        evalJob?.cancel()
        evalJob = viewLifecycleOwner.lifecycleScope.launch {
            val (history, brain) = withContext(Dispatchers.IO) {
                app.repository.getAllRoundsOnce() to app.repository.getAiBrainStateOnce()
            }
            val snapshot = withContext(Dispatchers.Default) {
                CouncilConsensusEngine.evaluateCouncil(
                    trackType = track,
                    trackSlot = slot,
                    vehicles = lineup,
                    history = history,
                    brainState = brain,
                    aiScoringEngine = app.aiScoringEngine
                )
            }
            lastManualSnapshot = snapshot
            if (_binding != null) {
                renderSnapshot(snapshot, isLiveOverlay = false)
            }
        }
    }

    private fun renderBestAvailableSnapshot() {
        if (_binding == null) return
        val live = OverlayStateBus.state.value.councilSnapshot
        val manual = lastManualSnapshot
        when {
            live != null && (manual == null || live.updatedAtMillis >= manual.updatedAtMillis) ->
                renderSnapshot(live, isLiveOverlay = true)
            manual != null -> renderSnapshot(manual, isLiveOverlay = false)
        }
    }

    private fun renderSnapshot(snapshot: CouncilAnalysisSnapshot, isLiveOverlay: Boolean) {
        val ctx = context ?: return
        val consensus = snapshot.consensus
        val winPct = consensus.blendedProbabilities[consensus.finalPick] ?: 0.0

        binding.txtCouncilWinningPick.text = String.format(
            Locale.US,
            "★ Final: %s (%.1f%%)",
            consensus.finalPick.name,
            winPct
        )
        val sourceLabel = if (isLiveOverlay) "Live Overlay" else "Manual Run"
        val judgeSuffix = consensus.stackingJudgeNote.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty()
        binding.txtCouncilRaceContext.text =
            "$sourceLabel • ${snapshot.trackType.name} Slot ${snapshot.trackSlot} • ${
                snapshot.lineup.joinToString(", ") { it.name }
            }$judgeSuffix"

        binding.txtCouncilAgreementBadge.text = consensus.consensusBadge
        val badgeColorRes = when (consensus.confidenceTier) {
            "HIGH" -> R.color.accent_emerald
            "MEDIUM" -> R.color.accent_amber
            else -> R.color.accent_rose
        }
        binding.txtCouncilAgreementBadge.setTextColor(ContextCompat.getColor(ctx, badgeColorRes))

        binding.txtCouncilSummaryVerdict.text = consensus.summaryLine
        binding.councilBlendedBarsContainer.visibility = View.VISIBLE

        val ordered = consensus.orderedVehicles
        val c1 = ordered.getOrNull(0)
        val c2 = ordered.getOrNull(1)
        val c3 = ordered.getOrNull(2)

        if (c1 != null) {
            val p1 = consensus.blendedProbabilities[c1] ?: 0.0
            binding.txtCouncilCarName1.text = "#1 ${c1.name}"
            binding.txtCouncilCarPct1.text = String.format(Locale.US, "%.1f%%", p1)
            binding.barCouncilCar1.progress = p1.toInt().coerceIn(0, 100)
        }
        if (c2 != null) {
            val p2 = consensus.blendedProbabilities[c2] ?: 0.0
            binding.txtCouncilCarName2.text = "#2 ${c2.name}"
            binding.txtCouncilCarPct2.text = String.format(Locale.US, "%.1f%%", p2)
            binding.barCouncilCar2.progress = p2.toInt().coerceIn(0, 100)
        }
        if (c3 != null) {
            val p3 = consensus.blendedProbabilities[c3] ?: 0.0
            binding.txtCouncilCarName3.text = "#3 ${c3.name}"
            binding.txtCouncilCarPct3.text = String.format(Locale.US, "%.1f%%", p3)
            binding.barCouncilCar3.progress = p3.toInt().coerceIn(0, 100)
        }

        renderModelCards(snapshot.models, snapshot.lineup, snapshot.totalElapsedMs)
    }

    private fun renderModelCards(
        models: List<LocalModelPrediction>,
        lineup: List<VehicleType>,
        totalElapsedMs: Long
    ) {
        val ctx = context ?: return
        binding.councilCardsContainer.removeAllViews()
        val inflater = LayoutInflater.from(ctx)

        binding.txtCouncilSeatsSummary.text = "${models.size}/${models.size} Active • ${totalElapsedMs}ms total"

        for (model in models) {
            val card = ItemCouncilAiCardBinding.inflate(inflater, binding.councilCardsContainer, false)
            card.txtMemberName.text = "${model.modelId.shortCode} • ${model.modelId.displayName}"
            card.txtMemberModel.text = model.modelId.specialty

            card.progressMemberThinking.visibility = View.GONE
            card.viewMemberStatusDot.visibility = View.VISIBLE

            when (model.confidenceTier) {
                "HIGH" -> {
                    card.viewMemberStatusDot.setBackgroundResource(R.drawable.bg_status_dot_green)
                    card.txtMemberStatusBadge.text = "HIGH"
                    card.txtMemberStatusBadge.setTextColor(ContextCompat.getColor(ctx, R.color.accent_emerald))
                }
                "MEDIUM" -> {
                    card.viewMemberStatusDot.setBackgroundResource(R.drawable.bg_status_dot_amber)
                    card.txtMemberStatusBadge.text = "MEDIUM"
                    card.txtMemberStatusBadge.setTextColor(ContextCompat.getColor(ctx, R.color.accent_amber))
                }
                else -> {
                    card.viewMemberStatusDot.setBackgroundResource(R.drawable.bg_status_dot_muted)
                    card.txtMemberStatusBadge.text = "LOW"
                    card.txtMemberStatusBadge.setTextColor(ContextCompat.getColor(ctx, R.color.text_secondary))
                }
            }

            card.txtMemberLatency.text = if (model.computeTimeMs <= 0L) "<1ms" else "${model.computeTimeMs}ms"

            val topPct = model.probabilities[model.topPick] ?: 0.0
            card.txtMemberTopPick.text = String.format(
                Locale.US,
                "Pick: %s (%.1f%%)",
                model.topPick.name,
                topPct
            )
            card.txtMemberTopPick.setTextColor(ContextCompat.getColor(ctx, R.color.accent_cyan))

            card.txtMemberAccuracyPill.text = if (model.historicalEvaluated > 0 && model.historicalAccuracyPercent != null) {
                val streakTag = if (model.currentStreak > 0) " • ${model.currentStreak}W" else ""
                String.format(
                    Locale.US,
                    "Acc %.0f%% (%d/%d)%s • %.2fx",
                    model.historicalAccuracyPercent,
                    model.historicalCorrect,
                    model.historicalEvaluated,
                    streakTag,
                    model.trustWeightApplied
                )
            } else {
                String.format(Locale.US, "No eval • %.2fx", model.trustWeightApplied)
            }

            val carsToShow = lineup.takeIf { it.size == 3 } ?: model.probabilities.keys.toList()
            card.txtMemberProbsStrip.visibility = View.VISIBLE
            card.txtMemberProbsStrip.text = carsToShow.joinToString("  |  ") { car ->
                val pct = model.probabilities[car] ?: 0.0
                String.format(Locale.US, "%s %.0f%%", car.name, pct)
            }
            card.txtMemberReason.text = model.reason

            binding.councilCardsContainer.addView(card.root)
        }
    }
}
