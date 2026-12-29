package com.chamet.autologger.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.chamet.autologger.ChametAutoLoggerApp
import com.chamet.autologger.R
import com.chamet.autologger.ai.AiInsightsSummary
import com.chamet.autologger.ai.cloud.AiProvider
import com.chamet.autologger.ai.council.CouncilConsensusEngine
import com.chamet.autologger.ai.council.ProviderAccuracyStat
import com.chamet.autologger.databinding.FragmentInsightsBinding
import com.chamet.autologger.databinding.ItemProviderAccuracyBinding
import com.chamet.autologger.databinding.ItemTrackInsightBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class InsightsFragment : Fragment() {

    private var _binding: FragmentInsightsBinding? = null
    private val binding get() = _binding!!

    private val app: ChametAutoLoggerApp
        get() = requireActivity().application as ChametAutoLoggerApp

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
        observeInsights()
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    private fun observeInsights() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(
                    app.repository.observeAllRounds(),
                    app.repository.observeAiBrainState()
                ) { rounds, brain ->
                    withContext(Dispatchers.Default) {
                        val summary = app.aiScoringEngine.computeInsights(rounds, brain)
                        val perAiStats = CouncilConsensusEngine.computePerAiAccuracy(rounds, brain)
                        summary to perAiStats
                    }
                }.collect { (summary, perAiStats) ->
                    renderSummary(summary, perAiStats)
                }
            }
        }
    }

    private fun renderSummary(
        summary: AiInsightsSummary,
        perAiStats: Map<AiProvider, ProviderAccuracyStat>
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

        // Render Per-AI Leaderboard
        val sortedProviders = perAiStats.values.sortedWith(
            compareByDescending<ProviderAccuracyStat> { it.hasData }
                .thenByDescending { it.accuracyPercent }
                .thenByDescending { it.evaluatedCount }
        )
        val leader = sortedProviders.firstOrNull { it.hasData }
        binding.txtInsightBestProvider.text = if (leader != null) {
            String.format(
                Locale.US,
                "Best Performer: %s (%.1f%% • %d/%d HITs)",
                leader.provider.badgeName,
                leader.accuracyPercent,
                leader.correctCount,
                leader.evaluatedCount
            )
        } else {
            "Tracks individual HIT/MISS accuracy for Local AI, Gemini, OpenRouter & Groq."
        }

        val inflater = LayoutInflater.from(ctx)
        binding.providerAccuracyContainer.removeAllViews()
        for (stat in sortedProviders) {
            val row = ItemProviderAccuracyBinding.inflate(
                inflater,
                binding.providerAccuracyContainer,
                false
            )
            row.txtProviderBadgeCode.text = stat.provider.shortCode
            row.txtProviderAccName.text = stat.provider.badgeName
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
                row.txtProviderAccMeta.text = buildString {
                    append(
                        String.format(
                            Locale.US,
                            "Recent %d: %.1f%% • Streak: %d",
                            stat.recentEvaluatedCount,
                            stat.recentAccuracyPercent,
                            stat.currentStreak
                        )
                    )
                    if (stat.lastModelUsed.isNotBlank() && stat.provider != AiProvider.LOCAL_AI) {
                        append(" • ${stat.lastModelUsed}")
                    }
                }
            } else {
                row.txtProviderAccPct.text = "-- (0 eval)"
                row.txtProviderAccPct.setTextColor(ContextCompat.getColor(ctx, R.color.text_muted))
                row.txtProviderBadgeCode.setBackgroundResource(R.drawable.bg_council_pill_muted)
                row.txtProviderBadgeCode.setTextColor(ContextCompat.getColor(ctx, R.color.text_muted))
                row.barProviderAcc.progress = 0
                row.txtProviderAccMeta.text = "No evaluated Council rounds for ${stat.provider.badgeName} yet."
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
}
