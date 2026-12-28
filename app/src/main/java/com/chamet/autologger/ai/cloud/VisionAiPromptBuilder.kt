package com.chamet.autologger.ai.cloud

import com.chamet.autologger.ai.AiPredictionResult
import com.chamet.autologger.domain.model.AiBrainState
import com.chamet.autologger.domain.model.RaceRound
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import java.util.Locale

data class HybridVisionPromptPayload(
    val systemPrompt: String,
    val userPrompt: String
)

object VisionAiPromptBuilder {

    const val SYSTEM_PROMPT = """You are an expert AI analyst for Chamet Racing. Analyze BOTH the attached masked game screenshot AND the OCR + historical statistics context.

STRICT CLASSIFICATION RULES:
- Valid detectedTrack values ONLY: HIGH, EXP, DIRT, DESS, BUMPY, POT
- Valid detectedSlot values ONLY: 1, 2, 3
- Valid vehicle names ONLY: MOTOR, CAR, SPORT, ATV, ORV, SUV, STOCK, MONSTER, SUPER
  * IMPORTANT: If a card says "STOCK CAR", normalize strictly to "STOCK" (NEVER "CAR").
  * If a card says "SPORTS CAR" or "SPORT CAR", normalize strictly to "SPORT".
  * If a card says "SUPER CAR", normalize strictly to "SUPER".
  * Return the 3 cars in left-to-right card order matching positions 1, 2, 3.

OUTPUT FORMAT RULES:
Return ONLY one valid JSON object with NO markdown fences, NO extra text, and this exact schema:
{
  "detectedTrack": "HIGH",
  "detectedSlot": 1,
  "detectedCars": ["STOCK", "CAR", "SUV"],
  "predictedWinner": "STOCK",
  "probabilities": {"STOCK": 52.0, "CAR": 28.0, "SUV": 20.0},
  "confidence": "HIGH",
  "reason": "Short 1-line insight combining track terrain cues + historical win rates"
}
Requirements:
- probabilities MUST contain all 3 detectedCars and sum strictly to 100.0.
- confidence MUST be one of: HIGH, MEDIUM, LOW.
- reason MUST be concise (<= 110 chars)."""

    fun buildPrompts(
        ocrTrack: TrackType?,
        ocrSlot: Int?,
        ocrLineup: List<VehicleType>,
        rawOcrText: String,
        history: List<RaceRound>,
        brainState: AiBrainState,
        localPrediction: AiPredictionResult?
    ): HybridVisionPromptPayload {
        val userPrompt = buildString {
            appendLine("=== ON-DEVICE OCR SNAPSHOT ===")
            appendLine("Detected Track: ${ocrTrack?.name ?: "UNKNOWN"}")
            appendLine("Detected Slot: ${ocrSlot?.toString() ?: "UNKNOWN"}")
            appendLine(
                "Detected Cars (L->R): ${
                    if (ocrLineup.isEmpty()) "UNKNOWN" else ocrLineup.joinToString(", ") { it.name }
                }"
            )
            val compactOcr = rawOcrText.replace("\n", " | ").trim().take(280)
            if (compactOcr.isNotBlank()) {
                appendLine("Raw OCR Snippet: $compactOcr")
            }

            appendLine()
            appendLine("=== HISTORICAL DATABASE CONTEXT ===")
            appendLine(
                String.format(
                    Locale.US,
                    "Total Logged Rounds: %d | AI Accuracy: %.1f%% (%d/%d) | Weights: %s",
                    history.size,
                    brainState.accuracyPercent,
                    brainState.correctCount,
                    brainState.evaluatedCount,
                    brainState.toWeightsSummary()
                )
            )

            val track = ocrTrack ?: localPrediction?.trackType
            val slot = ocrSlot ?: localPrediction?.trackSlot
            val lineup = when {
                ocrLineup.size == 3 -> ocrLineup
                localPrediction != null -> localPrediction.predictions.map { it.vehicle }
                else -> ocrLineup
            }

            if (track != null) {
                val trackRounds = history.filter { it.trackType == track }
                val exactRounds = if (slot != null) {
                    trackRounds.filter { it.trackSlot == slot }
                } else {
                    emptyList()
                }
                appendLine("Track '$track' Total Races: ${trackRounds.size} | Exact ($track-$slot) Races: ${exactRounds.size}")

                if (lineup.isNotEmpty()) {
                    appendLine("Candidate Historical Performance:")
                    for (car in lineup) {
                        val tApps = trackRounds.count { car in it.lineup }
                        val tWins = trackRounds.count { it.winner == car }
                        val tPct = if (tApps > 0) (tWins * 100.0) / tApps else 0.0

                        val eApps = exactRounds.count { car in it.lineup }
                        val eWins = exactRounds.count { it.winner == car }
                        val ePct = if (eApps > 0) (eWins * 100.0) / eApps else 0.0

                        val h2hSummary = lineup.filter { it != car }.joinToString(", ") { opp ->
                            val shared = history.filter { car in it.lineup && opp in it.lineup }
                            val w = shared.count { it.winner == car }
                            "vs ${opp.name}: $w/${shared.size}"
                        }

                        appendLine(
                            String.format(
                                Locale.US,
                                "- %s: Exact %d/%d (%.0f%%) | Track %d/%d (%.0f%%) | H2H [%s]",
                                car.name,
                                eWins,
                                eApps,
                                ePct,
                                tWins,
                                tApps,
                                tPct,
                                h2hSummary
                            )
                        )
                    }
                }

                val recentOnTrack = trackRounds.sortedByDescending { it.timestampMillis }.take(5)
                if (recentOnTrack.isNotEmpty()) {
                    appendLine("Recent $track Results:")
                    recentOnTrack.forEach { r ->
                        appendLine("  * S${r.trackSlot} [${r.lineup.joinToString(",") { it.name }}] -> WIN: ${r.winner.name}")
                    }
                }
            }

            if (localPrediction != null && localPrediction.predictions.isNotEmpty()) {
                appendLine()
                appendLine("=== LOCAL BASELINE AI ===")
                appendLine("Confidence: ${localPrediction.confidenceLabel}")
                localPrediction.predictions.forEach { p ->
                    appendLine(
                        String.format(
                            Locale.US,
                            "- %s: %.1f%% (%s)",
                            p.vehicle.name,
                            p.winProbabilityPercent,
                            p.reasonTag
                        )
                    )
                }
            }

            appendLine()
            append("Inspect the screenshot visually (track banner, slot, 3 vehicle cards) and respond with the strict JSON prediction now.")
        }

        return HybridVisionPromptPayload(
            systemPrompt = SYSTEM_PROMPT,
            userPrompt = userPrompt
        )
    }
}
