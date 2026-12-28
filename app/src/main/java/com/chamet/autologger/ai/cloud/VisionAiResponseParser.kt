package com.chamet.autologger.ai.cloud

import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import com.chamet.autologger.ocr.FuzzyMatcher
import java.util.Locale
import kotlin.math.roundToInt

data class ParsedVisionPrediction(
    val detectedTrack: TrackType?,
    val detectedSlot: Int?,
    val detectedCars: List<VehicleType>,
    val predictedWinner: VehicleType,
    val probabilities: Map<VehicleType, Double>,
    val confidence: String,
    val reason: String
)

object VisionAiResponseParser {

    fun parseModelJson(
        rawModelText: String,
        fallbackTrack: TrackType? = null,
        fallbackSlot: Int? = null,
        fallbackLineup: List<VehicleType> = emptyList()
    ): ParsedVisionPrediction? {
        val jsonText = extractOutermostJsonObject(rawModelText) ?: return null
        val map = MiniJson.parseObjectOrNull(jsonText) ?: return null

        val rawTrack = (map["detectedTrack"] ?: map["track"] ?: map["trackType"])?.toString()
        val detectedTrack = rawTrack?.let { normalizeTrack(it) } ?: fallbackTrack

        val rawSlot = map["detectedSlot"] ?: map["slot"] ?: map["trackSlot"]
        val parsedSlot = parseSlot(rawSlot) ?: fallbackSlot

        val parsedCars = parseVehicleList(
            rawCars = map["detectedCars"] ?: map["cars"] ?: map["lineup"]
        )
        val mergedCars = resolveThreeCars(
            cloudCars = parsedCars,
            fallbackLineup = fallbackLineup,
            probMapObj = map["probabilities"]
        )
        if (mergedCars.size != 3) return null

        val probMapRaw = parseProbabilities(
            probObj = map["probabilities"],
            cars = mergedCars
        )

        val explicitWinner = (map["predictedWinner"] ?: map["winner"] ?: map["pick"])
            ?.toString()
            ?.let { normalizeVehicle(it) }
            ?.takeIf { it in mergedCars }

        val normalizedProbs = if (probMapRaw.isNotEmpty()) {
            normalizeProbabilityMap(mergedCars, probMapRaw)
        } else if (explicitWinner != null) {
            mergedCars.associateWith { if (it == explicitWinner) 50.0 else 25.0 }
        } else {
            mapOf(
                mergedCars[0] to 34.0,
                mergedCars[1] to 33.0,
                mergedCars[2] to 33.0
            )
        }

        val predictedWinner = explicitWinner
            ?: normalizedProbs.maxByOrNull { it.value }?.key
            ?: mergedCars.first()

        val rawConf = map["confidence"]?.toString()?.trim()?.uppercase(Locale.US).orEmpty()
        val confidence = when {
            rawConf.contains("HIGH") -> "HIGH"
            rawConf.contains("MED") -> "MEDIUM"
            rawConf.contains("LOW") -> "LOW"
            else -> {
                val sortedVals = normalizedProbs.values.sortedDescending()
                val margin = (sortedVals.getOrNull(0) ?: 0.0) - (sortedVals.getOrNull(1) ?: 0.0)
                when {
                    margin >= 15.0 -> "HIGH"
                    margin >= 6.0 -> "MEDIUM"
                    else -> "LOW"
                }
            }
        }

        val reason = map["reason"]?.toString()
            ?.replace("\n", " ")
            ?.replace(Regex("""\s+"""), " ")
            ?.trim()
            ?.take(140)
            .orEmpty()
            .ifBlank { "Vision + stats evaluation" }

        return ParsedVisionPrediction(
            detectedTrack = detectedTrack,
            detectedSlot = parsedSlot,
            detectedCars = mergedCars,
            predictedWinner = predictedWinner,
            probabilities = normalizedProbs,
            confidence = confidence,
            reason = reason
        )
    }

    internal fun extractOutermostJsonObject(raw: String): String? {
        val cleaned = raw
            .replace(Regex("""```(?:json)?""", RegexOption.IGNORE_CASE), "")
            .replace("```", "")
            .trim()
        val start = cleaned.indexOf('{')
        if (start < 0) return null

        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until cleaned.length) {
            val ch = cleaned[i]
            if (inString) {
                if (escaped) {
                    escaped = false
                } else if (ch == '\\') {
                    escaped = true
                } else if (ch == '"') {
                    inString = false
                }
            } else {
                when (ch) {
                    '"' -> inString = true
                    '{' -> depth++
                    '}' -> {
                        depth--
                        if (depth == 0) {
                            return cleaned.substring(start, i + 1)
                        }
                    }
                }
            }
        }
        return null
    }

    private fun normalizeTrack(raw: String): TrackType? {
        val upper = raw.trim().uppercase(Locale.US)
        TrackType.entries.firstOrNull { it.name == upper }?.let { return it }
        return FuzzyMatcher.extractPrioritizedTrack(raw)?.value ?: FuzzyMatcher.matchTrack(raw)?.value
    }

    private fun normalizeVehicle(raw: String): VehicleType? {
        val upper = raw.trim().uppercase(Locale.US)
        VehicleType.entries.firstOrNull { it.name == upper }?.let { return it }
        return FuzzyMatcher.extractPrioritizedVehicles(raw).firstOrNull()?.value
            ?: FuzzyMatcher.matchVehicle(raw)?.value
    }

    private fun parseSlot(raw: Any?): Int? {
        return when (raw) {
            is Number -> raw.toInt().takeIf { it in 1..3 }
            is String -> Regex("""([123])""").find(raw)?.groupValues?.getOrNull(1)?.toIntOrNull()
            else -> null
        }
    }

    private fun parseVehicleList(rawCars: Any?): List<VehicleType> {
        return when (rawCars) {
            is List<*> -> rawCars.mapNotNull { item ->
                item?.toString()?.let { normalizeVehicle(it) }
            }.distinct()
            is String -> FuzzyMatcher.extractPrioritizedVehicles(rawCars).map { it.value }.distinct()
            else -> emptyList()
        }
    }

    private fun resolveThreeCars(
        cloudCars: List<VehicleType>,
        fallbackLineup: List<VehicleType>,
        probMapObj: Any?
    ): List<VehicleType> {
        val result = mutableListOf<VehicleType>()
        cloudCars.forEach { car ->
            if (car !in result && result.size < 3) result.add(car)
        }
        if (result.size < 3 && probMapObj is Map<*, *>) {
            probMapObj.keys.forEach { k ->
                val v = k?.toString()?.let { normalizeVehicle(it) }
                if (v != null && v !in result && result.size < 3) {
                    result.add(v)
                }
            }
        }
        if (result.size < 3) {
            fallbackLineup.forEach { car ->
                if (car !in result && result.size < 3) result.add(car)
            }
        }
        return result.take(3)
    }

    private fun parseProbabilities(
        probObj: Any?,
        cars: List<VehicleType>
    ): Map<VehicleType, Double> {
        if (probObj !is Map<*, *>) return emptyMap()
        val parsed = linkedMapOf<VehicleType, Double>()
        for ((k, v) in probObj) {
            val vehicle = k?.toString()?.let { normalizeVehicle(it) } ?: continue
            if (vehicle !in cars) continue
            val numeric = when (v) {
                is Number -> v.toDouble()
                is String -> v.replace("%", "").trim().toDoubleOrNull()
                else -> null
            } ?: continue
            parsed[vehicle] = numeric.coerceAtLeast(0.0)
        }
        return parsed
    }

    private fun normalizeProbabilityMap(
        cars: List<VehicleType>,
        rawMap: Map<VehicleType, Double>
    ): Map<VehicleType, Double> {
        val rawList = cars.map { rawMap[it] ?: 0.0 }
        val sum = rawList.sum()
        val scaled = if (sum > 1e-6) {
            rawList.map { (it / sum) * 100.0 }
        } else {
            List(cars.size) { 100.0 / cars.size }
        }

        val tenths = scaled.map { (it * 10.0).roundToInt() }.toMutableList()
        val diff = 1000 - tenths.sum()
        if (diff != 0) {
            val maxIdx = scaled.indices.maxByOrNull { scaled[it] } ?: 0
            tenths[maxIdx] = (tenths[maxIdx] + diff).coerceAtLeast(0)
        }

        return cars.indices.associate { idx ->
            cars[idx] to (tenths[idx] / 10.0)
        }
    }
}
