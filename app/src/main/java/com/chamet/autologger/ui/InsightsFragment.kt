package com.chamet.autologger.ui

import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.chamet.autologger.ChametAutoLoggerApp
import com.chamet.autologger.R
import com.chamet.autologger.ai.AiInsightsSummary
import com.chamet.autologger.ai.SelfTrainer
import com.chamet.autologger.ai.Step3InsightsSummary
import com.chamet.autologger.ai.council.CouncilConsensusEngine
import com.chamet.autologger.ai.council.ModelAccuracyStat
import com.chamet.autologger.databinding.FragmentInsightsBinding
import com.chamet.autologger.databinding.ItemProviderAccuracyBinding
import com.chamet.autologger.databinding.ItemTrackInsightBinding
import com.chamet.autologger.domain.model.SpeedMatrix
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs

class InsightsFragment : Fragment() {

    private var _binding: FragmentInsightsBinding? = null
    private val binding get() = _binding!!

    private val app: ChametAutoLoggerApp
        get() = requireActivity().application as ChametAutoLoggerApp

    private val selfTrainer by lazy { SelfTrainer() }

    private data class CombinedInsightsState(
        val summary: AiInsightsSummary,
        val leaderboard: List<ModelAccuracyStat>,
        val step3: Step3InsightsSummary,
        val speedMatrix: SpeedMatrix
    )

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentInsightsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        binding.btnResetSpeedMatrix.setOnClickListener {
            confirmResetSpeedMatrix()
        }
        observeInsights()
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    private fun observeInsights() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    combine(
                        app.repository.observeAllRounds(),
                        app.repository.observeAiBrainState(),
                        app.repository.observeSpeedMatrix()
                    ) { rounds, brain, matrix ->
                        withContext(Dispatchers.Default) {
                            val summary = app.aiScoringEngine.computeInsights(rounds, brain)
                            val leaderboard = CouncilConsensusEngine.computeLeaderboard(rounds, brain)
                            val step3 = selfTrainer.computeInsightsSummary(rounds, brain)
                            CombinedInsightsState(summary, leaderboard, step3, matrix)
                        }
                    }.collect { state ->
                        renderSummary(state.summary, state.leaderboard, state.step3, state.speedMatrix)
                    }
                }
                launch {
                    combine(
                        app.repository.observeLucky28Rounds(),
                        app.repository.observeLucky28BrainState()
                    ) { l28Rounds, l28Brain ->
                        l28Rounds to l28Brain
                    }.collect { (l28Rounds, l28Brain) ->
                        renderLucky28Insights(l28Rounds, l28Brain)
                    }
                }
            }
        }
    }

    private fun renderLucky28Insights(
        rounds: List<com.chamet.autologger.domain.model.Lucky28Round>,
        brain: com.chamet.autologger.domain.model.Lucky28BrainState
    ) {
        binding.txtL28InsightsSubtitle.text =
            "${rounds.size} rounds • ${brain.evaluatedCount} evaluated"
        binding.txtL28Top8Rate.text =
            String.format(java.util.Locale.US, "%.1f%%", brain.top8AccuracyPercent)
        binding.txtL28Top1Rate.text =
            String.format(java.util.Locale.US, "%.1f%%", brain.top1AccuracyPercent)
        val redAvoidPct = if (brain.evaluatedCount == 0) {
            100.0
        } else {
            (brain.redAvoidedSuccessCount * 100.0) / brain.evaluatedCount
        }
        binding.txtL28CleanRate.text =
            String.format(java.util.Locale.US, "%.1f%%", redAvoidPct)
        binding.txtL28StreakInfo.text = "${brain.currentStreak} / ${brain.bestStreak}"
        binding.txtL28WeightsBreakdown.text = brain.toWeightsSummary()
        if (rounds.isEmpty()) {
            binding.txtL28TopFrequentSums.text =
                "Top Frequent Sums (0-27): No Lucky 28 rounds logged yet"
        } else {
            val topSums = rounds.groupingBy { it.winnerSum }
                .eachCount()
                .entries
                .sortedWith(
                    compareByDescending<Map.Entry<Int, Int>> { it.value }.thenBy { it.key }
                )
                .take(8)
                .joinToString(" | ") { (sum, count) ->
                    val side = if (sum <= 13) "S" else "B"
                    val par = if (sum % 2 == 0) "E" else "O"
                    "$sum($side$par):${count}x"
                }
            binding.txtL28TopFrequentSums.text = "Top Frequent Sums: $topSums"
        }
    }

    private fun renderSummary(
        summary: AiInsightsSummary,
        leaderboard: List<ModelAccuracyStat>,
        step3: Step3InsightsSummary,
        speedMatrix: SpeedMatrix
    ) {
        val ctx = context ?: return

        val (streakLabel, streakColorRes) = when {
            summary.currentWinStreak > 0 ->
                "${summary.currentWinStreak} WIN" to R.color.accent_emerald
            summary.currentLossStreak > 0 ->
                "${summary.currentLossStreak} LOSS" to R.color.accent_rose
            else ->
                "0" to R.color.text_secondary
        }
        binding.txtInsightCurrentStreak.text = streakLabel
        binding.txtInsightCurrentStreak.setTextColor(ContextCompat.getColor(ctx, streakColorRes))
        binding.txtInsightStreakRecords.text =
            "Best W: ${summary.bestWinStreak} • Max L: ${summary.worstLossStreak}"

        binding.txtInsightAccuracy.text =
            String.format(Locale.US, "%.1f%%", summary.aiAccuracyPercent)
        binding.txtInsightRoundsMeta.text =
            "${summary.totalRounds} total • ${summary.evaluatedRounds} eval"

        val topFactor = summary.bestPerformingFactor
        val gainedFactor = summary.mostImprovedFactor
        val topSign = if (topFactor.deltaPercent >= 0) "+" else ""
        binding.txtInsightBestFactor.text = buildString {
            append(
                String.format(
                    Locale.US,
                    "%s — %.1f%% (%s%.1f%%)",
                    topFactor.label,
                    topFactor.weightPercent,
                    topSign,
                    topFactor.deltaPercent
                )
            )
            if (gainedFactor != null && gainedFactor.key != topFactor.key) {
                append(
                    String.format(
                        Locale.US,
                        " • Rising: %s (+%.1f%%)",
                        gainedFactor.label,
                        gainedFactor.deltaPercent
                    )
                )
            }
        }

        binding.txtInsightFactorBreakdown.text = summary.allFactorsSorted.joinToString("  |  ") {
            String.format(Locale.US, "%s %.1f%%", it.label, it.weightPercent)
        }

        // Render Step 3 Calibration Metrics
        val highHits = if (step3.highConfidenceEvaluated > 0) {
            ((step3.highConfidenceHitRatePercent * step3.highConfidenceEvaluated) / 100.0).toInt()
        } else {
            0
        }
        binding.txtInsightHighConfHit.text =
            String.format(Locale.US, "%.1f%%", step3.highConfidenceHitRatePercent)
        binding.txtInsightHighConfSub.text = "$highHits/${step3.highConfidenceEvaluated} picks"

        binding.txtInsightSkipRate.text =
            String.format(Locale.US, "%.1f%%", step3.skipRatePercent)
        binding.txtInsightSkipSub.text = "${step3.skipCount}/${step3.evaluatedRounds} skipped"

        val hiddenHits = if (step3.hiddenTrackEvaluated > 0) {
            ((step3.hiddenTrackAccuracyPercent * step3.hiddenTrackEvaluated) / 100.0).toInt()
        } else {
            0
        }
        binding.txtInsightHiddenAcc.text =
            String.format(Locale.US, "%.1f%%", step3.hiddenTrackAccuracyPercent)
        binding.txtInsightHiddenSub.text = "$hiddenHits/${step3.hiddenTrackEvaluated} hidden"

        binding.txtInsightStep3Weights.text = String.format(
            Locale.US,
            "Calibration: Speed %.1f%% | Odds %.1f%% | Momentum %.1f%% | Upsets %d",
            step3.speedWeightPercent,
            step3.oddsWeightPercent,
            step3.momentumWeightPercent,
            step3.upsetAlertCount
        )

        // Render interactive 6x9 Speed Matrix editor grid
        renderSpeedMatrixTable(speedMatrix)

        // Render 11-Model Local AI Leaderboard (#1..#11 ranked by live Accuracy %)
        val leader = leaderboard.firstOrNull { it.hasData }
        binding.txtInsightBestProvider.text = if (leader != null) {
            String.format(
                Locale.US,
                "#1 Leader: %s (%.1f%% • %d/%d HITs • w=%.2fx)",
                leader.modelId.displayName,
                leader.accuracyPercent,
                leader.correctCount,
                leader.evaluatedCount,
                leader.metaWeight
            )
        } else {
            "Ranks all 11 local models (#1–#11) + Stacking Judge weights by live accuracy %."
        }

        val inflater = LayoutInflater.from(ctx)
        binding.providerAccuracyContainer.removeAllViews()
        leaderboard.forEachIndexed { index, stat ->
            val rank = index + 1
            val row = ItemProviderAccuracyBinding.inflate(
                inflater,
                binding.providerAccuracyContainer,
                false
            )
            row.txtProviderBadgeCode.text = stat.modelId.shortCode
            row.txtProviderAccName.text = "#$rank ${stat.modelId.displayName}"
            if (stat.hasData) {
                val pct = stat.accuracyPercent
                row.txtProviderAccPct.text = String.format(
                    Locale.US,
                    "%.1f%% (%d/%d)",
                    pct,
                    stat.correctCount,
                    stat.evaluatedCount
                )
                val accColorRes = when {
                    pct >= 55.0 -> R.color.accent_emerald
                    pct >= 35.0 -> R.color.accent_amber
                    else -> R.color.accent_rose
                }
                row.txtProviderAccPct.setTextColor(ContextCompat.getColor(ctx, accColorRes))
                row.txtProviderBadgeCode.setBackgroundResource(
                    if (pct >= 55.0) R.drawable.bg_council_pill_green else R.drawable.bg_council_pill_amber
                )
                row.txtProviderBadgeCode.setTextColor(ContextCompat.getColor(ctx, accColorRes))
                row.barProviderAcc.progress = pct.toInt().coerceIn(0, 100)
                row.txtProviderAccMeta.text = String.format(
                    Locale.US,
                    "L%d: %.1f%% • Streak: %d • Weight: %.2fx • %s",
                    stat.recentEvaluatedCount,
                    stat.recentAccuracyPercent,
                    stat.currentStreak,
                    stat.metaWeight,
                    stat.modelId.specialty
                )
            } else {
                row.txtProviderAccPct.text = "-- (0 eval)"
                row.txtProviderAccPct.setTextColor(ContextCompat.getColor(ctx, R.color.text_muted))
                row.txtProviderBadgeCode.setBackgroundResource(R.drawable.bg_council_pill_muted)
                row.txtProviderBadgeCode.setTextColor(ContextCompat.getColor(ctx, R.color.text_muted))
                row.barProviderAcc.progress = 0
                row.txtProviderAccMeta.text =
                    "${stat.modelId.specialty} • Ready (Weight %.2fx)".format(Locale.US, stat.metaWeight)
            }
            binding.providerAccuracyContainer.addView(row.root)
        }

        binding.trackInsightsContainer.removeAllViews()
        for (insight in summary.trackInsights) {
            val rowBinding =
                ItemTrackInsightBinding.inflate(inflater, binding.trackInsightsContainer, false)
            rowBinding.txtTrackBadge.text = insight.trackType.name
            rowBinding.txtTrackRoundsCount.text = if (insight.totalRounds == 1) {
                "1 round"
            } else {
                "${insight.totalRounds} rounds"
            }

            if (insight.bestVehicle != null) {
                rowBinding.txtTrackBestVehicle.text = String.format(
                    Locale.US,
                    "★ %s • %.1f%% win rate",
                    insight.bestVehicle.name,
                    insight.winRatePercent
                )
                rowBinding.txtTrackBestVehicle.setTextColor(
                    ContextCompat.getColor(ctx, R.color.accent_emerald)
                )
                rowBinding.barTrackWinRate.progress = insight.winRatePercent.toInt().coerceIn(0, 100)
                rowBinding.txtTrackDetailMeta.text = buildString {
                    append("Wins: ${insight.bestVehicleWins}/${insight.bestVehicleAppearances} apps")
                    if (insight.trackAiAccuracyPercent != null) {
                        append(
                            String.format(
                                Locale.US,
                                " • Track AI: %.1f%% (%d)",
                                insight.trackAiAccuracyPercent,
                                insight.evaluatedRounds
                            )
                        )
                    } else {
                        append(" • Prior top: ${insight.priorTopVehicle.name}")
                    }
                }
            } else {
                rowBinding.txtTrackBestVehicle.text = "No races logged (Prior: ${insight.priorTopVehicle.name})"
                rowBinding.txtTrackBestVehicle.setTextColor(
                    ContextCompat.getColor(ctx, R.color.text_muted)
                )
                rowBinding.barTrackWinRate.progress = 0
                rowBinding.txtTrackDetailMeta.text = insight.trackType.description
            }

            binding.trackInsightsContainer.addView(rowBinding.root)
        }
    }

    private fun renderSpeedMatrixTable(matrix: SpeedMatrix) {
        val ctx = context ?: return
        val container = binding.speedMatrixTableContainer
        container.removeAllViews()

        val density = resources.displayMetrics.density
        val cellW = (52 * density).toInt()
        val labelW = (58 * density).toInt()
        val cellH = (32 * density).toInt()

        // Header row
        val headerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
        }
        headerRow.addView(
            makeMatrixCell(
                label = "TRK\\CAR",
                widthPx = labelW,
                heightPx = cellH,
                textColor = ContextCompat.getColor(ctx, R.color.accent_cyan),
                bgColor = ContextCompat.getColor(ctx, R.color.bg_primary),
                bold = true
            )
        )
        for (v in VehicleType.entries) {
            val shortV = if (v == VehicleType.MONSTER) "MNSTR" else v.name.take(5)
            headerRow.addView(
                makeMatrixCell(
                    label = shortV,
                    widthPx = cellW,
                    heightPx = cellH,
                    textColor = ContextCompat.getColor(ctx, R.color.text_secondary),
                    bgColor = ContextCompat.getColor(ctx, R.color.bg_primary),
                    bold = true
                )
            )
        }
        container.addView(headerRow)

        // 6 track rows × 9 vehicle columns
        for (track in TrackType.entries) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            row.addView(
                makeMatrixCell(
                    label = track.name,
                    widthPx = labelW,
                    heightPx = cellH,
                    textColor = ContextCompat.getColor(ctx, R.color.accent_cyan),
                    bgColor = ContextCompat.getColor(ctx, R.color.bg_surface_elevated),
                    bold = true
                )
            )
            for (vehicle in VehicleType.entries) {
                val speed = matrix.getSpeed(track, vehicle)
                val defSpeed = SpeedMatrix.DEFAULT.getSpeed(track, vehicle)
                val isModified = abs(speed - defSpeed) > 0.05
                val cellColor = when {
                    isModified -> ContextCompat.getColor(ctx, R.color.accent_amber)
                    speed >= 90.0 -> ContextCompat.getColor(ctx, R.color.accent_emerald)
                    speed <= 45.0 -> ContextCompat.getColor(ctx, R.color.text_muted)
                    else -> ContextCompat.getColor(ctx, R.color.text_primary)
                }
                val cellView = makeMatrixCell(
                    label = String.format(Locale.US, "%.0f", speed),
                    widthPx = cellW,
                    heightPx = cellH,
                    textColor = cellColor,
                    bgColor = ContextCompat.getColor(ctx, R.color.bg_surface_elevated),
                    bold = isModified || speed >= 90.0
                ).apply {
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        showEditSpeedCellDialog(track, vehicle, speed)
                    }
                }
                row.addView(cellView)
            }
            container.addView(row)
        }
    }

    private fun makeMatrixCell(
        label: String,
        widthPx: Int,
        heightPx: Int,
        textColor: Int,
        bgColor: Int,
        bold: Boolean
    ): TextView {
        return TextView(requireContext()).apply {
            text = label
            gravity = Gravity.CENTER
            textSize = 10.5f
            setTextColor(textColor)
            setBackgroundColor(bgColor)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(widthPx, heightPx).apply {
                setMargins(1, 1, 1, 1)
            }
        }
    }

    private fun showEditSpeedCellDialog(
        track: TrackType,
        vehicle: VehicleType,
        currentSpeed: Double
    ) {
        val ctx = context ?: return
        val input = EditText(ctx).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setText(String.format(Locale.US, "%.1f", currentSpeed))
            setSelection(text.length)
        }
        val defVal = SpeedMatrix.DEFAULT.getSpeed(track, vehicle)
        MaterialAlertDialogBuilder(ctx)
            .setTitle("Edit Speed: ${track.name} × ${vehicle.name}")
            .setMessage("Default value: ${String.format(Locale.US, "%.1f", defVal)} (Allowed: 1 – 200)")
            .setView(input)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Save") { _, _ ->
                val parsed = input.text?.toString()?.toDoubleOrNull()
                if (parsed == null || parsed < 1.0 || parsed > 200.0) {
                    Toast.makeText(ctx, "Enter a speed between 1 and 200", Toast.LENGTH_SHORT).show()
                } else {
                    viewLifecycleOwner.lifecycleScope.launch {
                        withContext(Dispatchers.IO) {
                            app.repository.updateSpeedCell(track, vehicle, parsed)
                        }
                        Toast.makeText(
                            ctx,
                            "Updated ${track.name} × ${vehicle.name} = $parsed",
                            Toast.LENGTH_SHORT
                        ).show()
                    }
                }
            }
            .show()
    }

    private fun confirmResetSpeedMatrix() {
        val ctx = context ?: return
        MaterialAlertDialogBuilder(ctx)
            .setTitle("Reset Speed Matrix?")
            .setMessage("Restore all 6×9 track-vehicle baseline speeds back to factory defaults?")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Reset") { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch {
                    withContext(Dispatchers.IO) {
                        app.repository.resetSpeedMatrixToDefaults()
                    }
                    Toast.makeText(ctx, "Speed Matrix restored to defaults", Toast.LENGTH_SHORT).show()
                }
            }
            .show()
    }
}
