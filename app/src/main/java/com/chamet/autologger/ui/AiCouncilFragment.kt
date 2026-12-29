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
import com.chamet.autologger.ai.cloud.AiProvider
import com.chamet.autologger.ai.cloud.VisionAiPromptBuilder
import com.chamet.autologger.ai.council.CouncilAnalysisSnapshot
import com.chamet.autologger.ai.council.CouncilConsensusEngine
import com.chamet.autologger.ai.council.CouncilMemberResult
import com.chamet.autologger.ai.council.CouncilMemberStatus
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

    private var manualTestJob: Job? = null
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
        manualTestJob?.cancel()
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
            (activity as? MainActivity)?.openTab(R.id.nav_ai_settings)
        }

        binding.btnRunCouncilAll.setOnClickListener {
            runParallelCouncilTest()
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
        runCouncilEvaluation(includeCloudApis = false)
    }

    private fun runParallelCouncilTest() {
        runCouncilEvaluation(includeCloudApis = true)
    }

    private fun runCouncilEvaluation(includeCloudApis: Boolean) {
        val track = TrackType.entries[binding.spinnerCouncilTrack.selectedItemPosition]
        val slot = binding.spinnerCouncilSlot.selectedItemPosition + 1
        val car1 = VehicleType.entries[binding.spinnerCouncilCar1.selectedItemPosition]
        val car2 = VehicleType.entries[binding.spinnerCouncilCar2.selectedItemPosition]
        val car3 = VehicleType.entries[binding.spinnerCouncilCar3.selectedItemPosition]

        val lineup = listOf(car1, car2, car3).distinct()
        if (lineup.size < 3) {
            binding.txtCouncilSummaryVerdict.text =
                "Select 3 distinct vehicles above to run the Multi-AI Council."
            return
        }

        manualTestJob?.cancel()
        if (includeCloudApis) {
            binding.btnRunCouncilAll.isEnabled = false
            binding.btnRunCouncilAll.text = "Running Council AIs in Parallel..."
        }

        manualTestJob = viewLifecycleOwner.lifecycleScope.launch {
            try {
                val history = withContext(Dispatchers.IO) {
                    app.repository.getAllRoundsOnce()
                }
                val brain = withContext(Dispatchers.IO) {
                    app.repository.getAiBrainStateOnce()
                }
                val localBaseline = withContext(Dispatchers.Default) {
                    app.aiScoringEngine.predict(
                        trackType = track,
                        trackSlot = slot,
                        candidates = lineup,
                        history = history,
                        brainState = brain
                    )
                }
                val prompts = withContext(Dispatchers.Default) {
                    VisionAiPromptBuilder.buildPrompts(
                        ocrTrack = track,
                        ocrSlot = slot,
                        ocrLineup = lineup,
                        rawOcrText = "${track.name} $slot | ${lineup.joinToString(" ") { it.name }}",
                        history = history,
                        brainState = brain,
                        localPrediction = localBaseline
                    )
                }
                val configs = app.multiProviderAiManager.buildConfigsFromPreferences(app.preferences)
                val primary = AiProvider.fromId(app.preferences.primaryAiProviderId)
                val cloudEnabled = includeCloudApis && app.preferences.hybridCloudAiEnabled
                val signature = "${track.name}-$slot-${lineup.joinToString(",") { it.name }}"

                app.multiAICouncilManager.runCouncilParallel(
                    roundSignature = signature,
                    prompts = prompts,
                    imageBase64Jpeg = null,
                    configs = configs,
                    cloudEnabled = cloudEnabled,
                    primaryMode = primary,
                    fallbackTrack = track,
                    fallbackSlot = slot,
                    fallbackLineup = lineup,
                    history = history,
                    brainState = brain,
                    localPrediction = localBaseline,
                    aiEngine = app.aiScoringEngine,
                    onModelAutoHealed = { provider, healedModel ->
                        app.preferences.updateModelForProvider(provider, healedModel)
                    },
                    onSnapshotUpdate = { snapshot ->
                        lastManualSnapshot = snapshot
                        if (_binding != null) {
                            renderSnapshot(snapshot, isLiveOverlay = false)
                        }
                    }
                )
            } finally {
                if (_binding != null && includeCloudApis) {
                    binding.btnRunCouncilAll.isEnabled = true
                    binding.btnRunCouncilAll.text = "Run All Enabled AIs in Parallel"
                }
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
            else -> renderEmptyStandbySeats()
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
        binding.txtCouncilRaceContext.text =
            "$sourceLabel • ${snapshot.trackType.name} Slot ${snapshot.trackSlot} • ${
                snapshot.lineup.joinToString(", ") { it.name }
            }"

        binding.txtCouncilAgreementBadge.text = if (snapshot.isSettled) {
            consensus.consensusBadge
        } else {
            "${consensus.agreementShortLabel} • THINKING"
        }
        val badgeColorRes = when {
            !snapshot.isSettled -> R.color.accent_amber
            consensus.confidenceTier == "HIGH" -> R.color.accent_emerald
            consensus.confidenceTier == "MEDIUM" -> R.color.accent_amber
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

        renderMemberCards(snapshot.members, snapshot.lineup)
    }

    private fun renderEmptyStandbySeats() {
        val prefs = app.preferences
        val cloudAllowed = prefs.hybridCloudAiEnabled &&
            AiProvider.fromId(prefs.primaryAiProviderId) != AiProvider.LOCAL_AI
        val members = listOf(
            CouncilMemberResult(
                provider = AiProvider.LOCAL_AI,
                modelId = AiProvider.LOCAL_AI.defaultModel,
                status = CouncilMemberStatus.UNCONFIGURED,
                statusDetail = "Standby — ready for race scan or test run"
            ),
            CouncilMemberResult(
                provider = AiProvider.GEMINI,
                modelId = prefs.geminiModel,
                status = if (cloudAllowed && prefs.geminiEnabled && prefs.geminiApiKey.isBlank()) {
                    CouncilMemberStatus.UNCONFIGURED
                } else if (!cloudAllowed || !prefs.geminiEnabled) {
                    CouncilMemberStatus.DISABLED
                } else {
                    CouncilMemberStatus.UNCONFIGURED
                },
                statusDetail = if (prefs.geminiApiKey.isBlank()) {
                    "No API Key — configure in AI API tab"
                } else {
                    "Ready for parallel prediction"
                }
            ),
            CouncilMemberResult(
                provider = AiProvider.OPENROUTER,
                modelId = prefs.openRouterModel,
                status = if (!cloudAllowed || !prefs.openRouterEnabled) {
                    CouncilMemberStatus.DISABLED
                } else {
                    CouncilMemberStatus.UNCONFIGURED
                },
                statusDetail = if (prefs.openRouterApiKey.isBlank()) {
                    "No API Key — configure in AI API tab"
                } else {
                    "Ready for parallel prediction"
                }
            ),
            CouncilMemberResult(
                provider = AiProvider.GROQ,
                modelId = prefs.groqModel,
                status = if (!cloudAllowed || !prefs.groqEnabled) {
                    CouncilMemberStatus.DISABLED
                } else {
                    CouncilMemberStatus.UNCONFIGURED
                },
                statusDetail = if (prefs.groqApiKey.isBlank()) {
                    "No API Key — configure in AI API tab"
                } else {
                    "Ready for parallel prediction"
                }
            )
        )
        renderMemberCards(members, emptyList())
    }

    private fun renderMemberCards(
        members: List<CouncilMemberResult>,
        lineup: List<VehicleType>
    ) {
        val ctx = context ?: return
        binding.councilCardsContainer.removeAllViews()
        val inflater = LayoutInflater.from(ctx)

        val displayMembers = members.filter { member ->
            member.provider == AiProvider.LOCAL_AI || member.status != CouncilMemberStatus.DISABLED
        }
        val activeCount = displayMembers.count { it.status == CouncilMemberStatus.ACTIVE }
        val thinkingCount = displayMembers.count { it.status == CouncilMemberStatus.THINKING }
        binding.txtCouncilSeatsSummary.text = when {
            thinkingCount > 0 -> "$thinkingCount thinking • $activeCount active"
            else -> "$activeCount/${displayMembers.size} Active"
        }

        for (member in displayMembers) {
            val card = ItemCouncilAiCardBinding.inflate(inflater, binding.councilCardsContainer, false)
            card.txtMemberName.text = member.provider.displayTitle
            card.txtMemberModel.text = if (member.provider == AiProvider.LOCAL_AI) {
                "6-Factor Self-Learning Engine"
            } else {
                member.modelId
            }

            when (member.status) {
                CouncilMemberStatus.THINKING -> {
                    card.progressMemberThinking.visibility = View.VISIBLE
                    card.viewMemberStatusDot.visibility = View.GONE
                    card.txtMemberStatusBadge.text = "Thinking..."
                    card.txtMemberStatusBadge.setTextColor(ContextCompat.getColor(ctx, R.color.accent_amber))
                    card.txtMemberLatency.text = "..."
                }
                CouncilMemberStatus.ACTIVE -> {
                    card.progressMemberThinking.visibility = View.GONE
                    card.viewMemberStatusDot.visibility = View.VISIBLE
                    card.viewMemberStatusDot.setBackgroundResource(R.drawable.bg_status_dot_green)
                    card.txtMemberStatusBadge.text = "Active"
                    card.txtMemberStatusBadge.setTextColor(ContextCompat.getColor(ctx, R.color.accent_emerald))
                    card.txtMemberLatency.text = if (member.provider == AiProvider.LOCAL_AI) {
                        "<1ms"
                    } else {
                        "${member.latencyMs}ms"
                    }
                }
                CouncilMemberStatus.RATE_LIMITED -> {
                    card.progressMemberThinking.visibility = View.GONE
                    card.viewMemberStatusDot.visibility = View.VISIBLE
                    card.viewMemberStatusDot.setBackgroundResource(R.drawable.bg_status_dot_amber)
                    card.txtMemberStatusBadge.text = "Rate Limited"
                    card.txtMemberStatusBadge.setTextColor(ContextCompat.getColor(ctx, R.color.accent_amber))
                    card.txtMemberLatency.text = if (member.latencyMs > 0) "${member.latencyMs}ms" else "--"
                }
                CouncilMemberStatus.ERROR -> {
                    card.progressMemberThinking.visibility = View.GONE
                    card.viewMemberStatusDot.visibility = View.VISIBLE
                    card.viewMemberStatusDot.setBackgroundResource(R.drawable.bg_status_dot_rose)
                    card.txtMemberStatusBadge.text = "Error"
                    card.txtMemberStatusBadge.setTextColor(ContextCompat.getColor(ctx, R.color.accent_rose))
                    card.txtMemberLatency.text = if (member.latencyMs > 0) "${member.latencyMs}ms" else "--"
                }
                CouncilMemberStatus.UNCONFIGURED,
                CouncilMemberStatus.DISABLED -> {
                    card.progressMemberThinking.visibility = View.GONE
                    card.viewMemberStatusDot.visibility = View.VISIBLE
                    card.viewMemberStatusDot.setBackgroundResource(R.drawable.bg_status_dot_muted)
                    card.txtMemberStatusBadge.text = member.status.displayLabel
                    card.txtMemberStatusBadge.setTextColor(ContextCompat.getColor(ctx, R.color.text_muted))
                    card.txtMemberLatency.text = "--"
                }
            }

            if (member.status == CouncilMemberStatus.ACTIVE && member.topPick != null) {
                val topPct = member.probabilities[member.topPick] ?: 0.0
                card.txtMemberTopPick.text = String.format(
                    Locale.US,
                    "Pick: %s (%.1f%%)",
                    member.topPick.name,
                    topPct
                )
                card.txtMemberTopPick.setTextColor(ContextCompat.getColor(ctx, R.color.accent_cyan))

                val accText = if (member.historicalEvaluated > 0 && member.historicalAccuracyPercent != null) {
                    String.format(
                        Locale.US,
                        "Acc %.0f%% (%d/%d) • w=%.2f",
                        member.historicalAccuracyPercent,
                        member.historicalCorrect,
                        member.historicalEvaluated,
                        member.trustWeightApplied
                    )
                } else {
                    String.format(Locale.US, "Weight %.2fx", member.trustWeightApplied)
                }
                card.txtMemberAccuracyPill.text = accText

                val carsToShow = lineup.takeIf { it.size == 3 } ?: member.probabilities.keys.toList()
                card.txtMemberProbsStrip.visibility = View.VISIBLE
                card.txtMemberProbsStrip.text = carsToShow.joinToString("  |  ") { car ->
                    val pct = member.probabilities[car] ?: 0.0
                    String.format(Locale.US, "%s %.0f%%", car.name, pct)
                }
                card.txtMemberReason.text = member.reason.ifBlank { member.statusDetail }
            } else if (member.status == CouncilMemberStatus.THINKING) {
                card.txtMemberTopPick.text = "Analyzing in parallel..."
                card.txtMemberTopPick.setTextColor(ContextCompat.getColor(ctx, R.color.accent_amber))
                card.txtMemberAccuracyPill.text = formatAccPillOnly(member)
                card.txtMemberProbsStrip.visibility = View.GONE
                card.txtMemberReason.text = "Waiting for response from ${member.provider.badgeName}..."
            } else if (member.isOfflineOrLimited) {
                card.txtMemberTopPick.text = "Offline / Limit"
                card.txtMemberTopPick.setTextColor(ContextCompat.getColor(ctx, R.color.accent_rose))
                card.txtMemberAccuracyPill.text = formatAccPillOnly(member)
                card.txtMemberProbsStrip.visibility = View.GONE
                card.txtMemberReason.text = member.statusDetail
            } else {
                card.txtMemberTopPick.text = "Seat Not Active"
                card.txtMemberTopPick.setTextColor(ContextCompat.getColor(ctx, R.color.text_muted))
                card.txtMemberAccuracyPill.text = formatAccPillOnly(member)
                card.txtMemberProbsStrip.visibility = View.GONE
                card.txtMemberReason.text = member.statusDetail
                card.root.setOnClickListener {
                    (activity as? MainActivity)?.openTab(R.id.nav_ai_settings)
                }
            }

            binding.councilCardsContainer.addView(card.root)
        }
    }

    private fun formatAccPillOnly(member: CouncilMemberResult): String {
        return if (member.historicalEvaluated > 0 && member.historicalAccuracyPercent != null) {
            String.format(
                Locale.US,
                "Acc %.0f%% (%d/%d)",
                member.historicalAccuracyPercent,
                member.historicalCorrect,
                member.historicalEvaluated
            )
        } else {
            "No eval yet"
        }
    }
}
