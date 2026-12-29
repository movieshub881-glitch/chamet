package com.chamet.autologger.data.importdata

import com.chamet.autologger.data.local.MiniJson
import com.chamet.autologger.domain.model.AiBrainState
import com.chamet.autologger.domain.model.CouncilMemberRoundOutcome
import com.chamet.autologger.domain.model.LocalModelAccuracyState
import com.chamet.autologger.domain.model.RaceRound
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import com.chamet.autologger.ocr.FuzzyMatcher
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

data class ChametBackupPayload(
    val schemaVersion: Int,
    val exportedAtMillis: Long,
    val exportedAt: String,
    val brainState: AiBrainState?,
    val rounds: List<RaceRound>
)

sealed class BackupParseResult {
    data class Success(val payload: ChametBackupPayload) : BackupParseResult()
    data class Failure(val reason: String) : BackupParseResult()
}

/**
 * Zero-dependency pure Kotlin JSON serializer/parser for full DB + AI brain backup and restore.
 * Works identically on Android devices and JVM unit tests.
 */
object BackupJsonCodec {

    const val BACKUP_FORMAT = "chamet_auto_logger_backup"
    const val SCHEMA_VERSION = 3

    private val DISPLAY_TIME_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.US)

    fun serializeBackup(
        rounds: List<RaceRound>,
        brainState: AiBrainState,
        exportedAtMillis: Long = System.currentTimeMillis()
    ): String {
        val exportedAt = formatTimestamp(exportedAtMillis)
        val orderedRounds = rounds.sortedBy { it.timestampMillis }
        return buildString {
            append("{\n")
            appendJsonField("format", BACKUP_FORMAT, indent = 2, comma = true)
            appendJsonField("schemaVersion", SCHEMA_VERSION, indent = 2, comma = true)
            appendJsonField("exportedAtMillis", exportedAtMillis, indent = 2, comma = true)
            appendJsonField("exportedAt", exportedAt, indent = 2, comma = true)

            append("  \"brainState\": {\n")
            appendJsonField("exactWeight", brainState.exactWeight, indent = 4, comma = true)
            appendJsonField("slotWeight", brainState.slotWeight, indent = 4, comma = true)
            appendJsonField("trackWeight", brainState.trackWeight, indent = 4, comma = true)
            appendJsonField("h2hWeight", brainState.h2hWeight, indent = 4, comma = true)
            appendJsonField("formWeight", brainState.formWeight, indent = 4, comma = true)
            appendJsonField("posWeight", brainState.posWeight, indent = 4, comma = true)
            appendJsonField("evaluatedCount", brainState.evaluatedCount, indent = 4, comma = true)
            appendJsonField("correctCount", brainState.correctCount, indent = 4, comma = true)
            appendJsonField("currentStreak", brainState.currentStreak, indent = 4, comma = true)
            val hasModelStats = brainState.modelStats.isNotEmpty()
            appendJsonField("bestStreak", brainState.bestStreak, indent = 4, comma = true)
            if (hasModelStats) {
                appendModelStatsObject(brainState.modelStats, trailingComma = true)
            }
            appendStep3CalibrationObject(brainState.step3Calibration)
            append("  },\n")

            append("  \"rounds\": [")
            if (orderedRounds.isEmpty()) {
                append("]\n")
            } else {
                append("\n")
                orderedRounds.forEachIndexed { index, r ->
                    val trailingComma = if (index < orderedRounds.lastIndex) "," else ""
                    append("    {\n")
                    appendJsonField("timestampMillis", r.timestampMillis, indent = 6, comma = true)
                    appendJsonField("formattedTimestamp", r.formattedTimestamp, indent = 6, comma = true)
                    appendJsonField("trackType", r.trackType.name, indent = 6, comma = true)
                    appendJsonField("trackSlot", r.trackSlot, indent = 6, comma = true)
                    appendJsonField("vehicle1", r.vehicle1.name, indent = 6, comma = true)
                    appendJsonField("vehicle2", r.vehicle2.name, indent = 6, comma = true)
                    appendJsonField("vehicle3", r.vehicle3.name, indent = 6, comma = true)
                    appendJsonField("winner", r.winner.name, indent = 6, comma = true)
                    appendJsonField("predictedWinner", r.predictedWinner?.name, indent = 6, comma = true)
                    appendJsonField("predictedWinPercent", r.predictedWinPercent, indent = 6, comma = true)
                    appendJsonField("predictionDetails", r.predictionDetails, indent = 6, comma = true)
                    appendJsonField("hitMissStatus", r.hitMissStatus, indent = 6, comma = true)
                    appendJsonField("councilAgreement", r.councilAgreement, indent = 6, comma = true)
                    appendJsonField("councilSummary", r.councilSummary, indent = 6, comma = true)
                    append("      \"segmentPercentages\": ")
                    append(MiniJson.stringify(r.segmentPercentages.mapKeys { it.key.name }))
                    append(",\n")
                    append("      \"predictedHiddenTracks\": ")
                    append(MiniJson.stringify(r.predictedHiddenTracks))
                    append(",\n")
                    appendJsonField("hiddenTrackHit", r.hiddenTrackHit, indent = 6, comma = true)
                    appendJsonField("speedSignal", r.speedSignal, indent = 6, comma = true)
                    appendJsonField("effectiveSpeedDetails", r.effectiveSpeedDetails, indent = 6, comma = true)
                    append("      \"oddsMap\": ")
                    append(MiniJson.stringify(r.oddsMap.mapKeys { it.key.name }))
                    append(",\n")
                    append("      \"memberOutcomes\": ")
                    appendMemberOutcomesArray(r.memberOutcomes)
                    append("\n")
                    append("    }$trailingComma\n")
                }
                append("  ]\n")
            }
            append("}")
        }
    }

    private fun StringBuilder.appendStep3CalibrationObject(
        cal: com.chamet.autologger.domain.model.Step3CalibrationState
    ) {
        append("    \"step3Calibration\": ")
        append(
            MiniJson.stringify(
                linkedMapOf<String, Any?>(
                    "speedWeight" to cal.speedWeight,
                    "oddsWeight" to cal.oddsWeight,
                    "momentumWeight" to cal.momentumWeight,
                    "evaluatedRounds" to cal.evaluatedRounds,
                    "highConfidenceEvaluated" to cal.highConfidenceEvaluated,
                    "highConfidenceHits" to cal.highConfidenceHits,
                    "upsetAlertCount" to cal.upsetAlertCount,
                    "upsetHits" to cal.upsetHits,
                    "skipCount" to cal.skipCount,
                    "hiddenTrackEvaluated" to cal.hiddenTrackEvaluated,
                    "hiddenTrackHits" to cal.hiddenTrackHits,
                    "transitionStateJson" to cal.transitionStateJson
                )
            )
        )
        append("\n")
    }

    private fun StringBuilder.appendModelStatsObject(
        stats: Map<String, LocalModelAccuracyState>,
        trailingComma: Boolean = false
    ) {
        append("    \"modelStats\": {\n")
        val entries = stats.entries.toList()
        entries.forEachIndexed { idx, (key, stat) ->
            val comma = if (idx < entries.lastIndex) "," else ""
            append("      ")
            append("\"")
            append(key.replace("\\", "\\\\").replace("\"", "\\\""))
            append("\": ")
            append(
                MiniJson.stringify(
                    linkedMapOf(
                        "evaluatedCount" to stat.evaluatedCount,
                        "correctCount" to stat.correctCount,
                        "currentStreak" to stat.currentStreak,
                        "bestStreak" to stat.bestStreak
                    )
                )
            )
            append("$comma\n")
        }
        append(if (trailingComma) "    },\n" else "    }\n")
    }

    fun parseBackup(rawJson: String): BackupParseResult {
        val trimmed = rawJson.trim()
        if (trimmed.isEmpty()) {
            return BackupParseResult.Failure("JSON input is empty.")
        }

        val parsed: Any? = try {
            MiniJsonParser(trimmed).parseValue()
        } catch (e: IllegalArgumentException) {
            return BackupParseResult.Failure("Invalid JSON syntax: ${e.message}")
        }

        val rawRoundMaps: List<Map<String, Any?>>
        var parsedBrain: AiBrainState? = null
        var schemaVersion = SCHEMA_VERSION
        var exportedAtMillis = 0L
        var exportedAt = ""

        when (parsed) {
            is Map<*, *> -> {
                @Suppress("UNCHECKED_CAST")
                val root = parsed as Map<String, Any?>
                schemaVersion = root["schemaVersion"].asIntOrNull() ?: SCHEMA_VERSION
                exportedAtMillis = root["exportedAtMillis"].asLongOrNull() ?: 0L
                exportedAt = root["exportedAt"]?.toString().orEmpty()

                val brainObj = root["brainState"] ?: root["brain"] ?: root["weights"]
                if (brainObj is Map<*, *>) {
                    @Suppress("UNCHECKED_CAST")
                    parsedBrain = parseBrainState(brainObj as Map<String, Any?>)
                }

                val roundsObj = root["rounds"] ?: root["records"] ?: root["history"] ?: root["data"]
                rawRoundMaps = when (roundsObj) {
                    is List<*> -> roundsObj.filterIsInstance<Map<String, Any?>>()
                    null -> {
                        // Single round object fallback
                        if (root.containsKey("trackType") || root.containsKey("track")) {
                            listOf(root)
                        } else {
                            return BackupParseResult.Failure("Backup JSON does not contain a 'rounds' array.")
                        }
                    }
                    else -> return BackupParseResult.Failure("Invalid 'rounds' field in JSON.")
                }
            }
            is List<*> -> {
                rawRoundMaps = parsed.filterIsInstance<Map<String, Any?>>()
            }
            else -> {
                return BackupParseResult.Failure("Expected JSON object or array of race rounds.")
            }
        }

        val nowFallback = System.currentTimeMillis()
        val parsedRounds = mutableListOf<RaceRound>()
        rawRoundMaps.forEachIndexed { index, map ->
            val round = parseRoundMap(map, fallbackTimestampMillis = nowFallback + index * 1000L)
            if (round != null) {
                parsedRounds.add(round)
            }
        }

        if (parsedRounds.isEmpty() && parsedBrain == null) {
            return BackupParseResult.Failure("No valid race rounds or AI brain data found in JSON.")
        }

        return BackupParseResult.Success(
            ChametBackupPayload(
                schemaVersion = schemaVersion,
                exportedAtMillis = exportedAtMillis,
                exportedAt = exportedAt,
                brainState = parsedBrain,
                rounds = parsedRounds
            )
        )
    }

    private fun parseBrainState(map: Map<String, Any?>): AiBrainState {
        val rawModelStats = map["modelStats"] as? Map<*, *>
        val parsedModelStats = linkedMapOf<String, LocalModelAccuracyState>()
        if (rawModelStats != null) {
            for ((k, v) in rawModelStats) {
                val key = k?.toString()?.takeIf { it.isNotBlank() } ?: continue
                val statMap = v as? Map<*, *> ?: continue
                parsedModelStats[key] = LocalModelAccuracyState(
                    evaluatedCount = (statMap["evaluatedCount"].asIntOrNull() ?: 0).coerceAtLeast(0),
                    correctCount = (statMap["correctCount"].asIntOrNull() ?: 0).coerceAtLeast(0),
                    currentStreak = (statMap["currentStreak"].asIntOrNull() ?: 0).coerceAtLeast(0),
                    bestStreak = (statMap["bestStreak"].asIntOrNull() ?: 0).coerceAtLeast(0)
                )
            }
        }
        val rawStep3 = map["step3Calibration"] as? Map<*, *>
        val parsedStep3 = if (rawStep3 != null) {
            fun d(key: String, def: Double): Double = rawStep3[key].asDoubleOrNull() ?: def
            fun i(key: String, def: Int): Int = rawStep3[key].asIntOrNull() ?: def
            com.chamet.autologger.domain.model.Step3CalibrationState(
                speedWeight = d("speedWeight", 55.0).coerceAtLeast(5.0),
                oddsWeight = d("oddsWeight", 30.0).coerceAtLeast(5.0),
                momentumWeight = d("momentumWeight", 15.0).coerceAtLeast(5.0),
                evaluatedRounds = i("evaluatedRounds", 0).coerceAtLeast(0),
                highConfidenceEvaluated = i("highConfidenceEvaluated", 0).coerceAtLeast(0),
                highConfidenceHits = i("highConfidenceHits", 0).coerceAtLeast(0),
                upsetAlertCount = i("upsetAlertCount", 0).coerceAtLeast(0),
                upsetHits = i("upsetHits", 0).coerceAtLeast(0),
                skipCount = i("skipCount", 0).coerceAtLeast(0),
                hiddenTrackEvaluated = i("hiddenTrackEvaluated", 0).coerceAtLeast(0),
                hiddenTrackHits = i("hiddenTrackHits", 0).coerceAtLeast(0),
                transitionStateJson = rawStep3["transitionStateJson"]?.toString().orEmpty()
            )
        } else {
            com.chamet.autologger.domain.model.Step3CalibrationState()
        }

        return AiBrainState(
            exactWeight = map["exactWeight"].asDoubleOrNull() ?: 40.0,
            slotWeight = map["slotWeight"].asDoubleOrNull() ?: 24.0,
            trackWeight = map["trackWeight"].asDoubleOrNull() ?: 16.0,
            h2hWeight = map["h2hWeight"].asDoubleOrNull() ?: 8.0,
            formWeight = map["formWeight"].asDoubleOrNull() ?: 7.0,
            posWeight = map["posWeight"].asDoubleOrNull() ?: 5.0,
            evaluatedCount = (map["evaluatedCount"].asIntOrNull() ?: 0).coerceAtLeast(0),
            correctCount = (map["correctCount"].asIntOrNull() ?: 0).coerceAtLeast(0),
            currentStreak = (map["currentStreak"].asIntOrNull() ?: 0).coerceAtLeast(0),
            bestStreak = (map["bestStreak"].asIntOrNull() ?: 0).coerceAtLeast(0),
            modelStats = parsedModelStats,
            step3Calibration = parsedStep3
        )
    }

    private fun parseRoundMap(
        map: Map<String, Any?>,
        fallbackTimestampMillis: Long
    ): RaceRound? {
        val rawTrack = (map["trackType"] ?: map["track"] ?: map["trackName"])?.toString()
            ?: return null
        val trackType = resolveTrackType(rawTrack) ?: return null

        val rawSlot = map["trackSlot"] ?: map["slot"]
        val trackSlot = rawSlot.asIntOrNull()?.coerceIn(1, 3)
            ?: RaceLogImporter.extractSlotFromText(rawTrack)
            ?: 1

        val vehicles: List<VehicleType> = when {
            map["vehicle1"] != null && map["vehicle2"] != null && map["vehicle3"] != null -> {
                val v1 = resolveVehicleType(map["vehicle1"].toString())
                val v2 = resolveVehicleType(map["vehicle2"].toString())
                val v3 = resolveVehicleType(map["vehicle3"].toString())
                if (v1 != null && v2 != null && v3 != null) listOf(v1, v2, v3) else emptyList()
            }
            map["lineup"] is List<*> -> {
                (map["lineup"] as List<*>).mapNotNull { resolveVehicleType(it?.toString().orEmpty()) }
            }
            map["lineup"] is String -> {
                RaceLogImporter.parseLineupText(map["lineup"].toString())
            }
            else -> emptyList()
        }
        if (vehicles.size < 3) return null

        val winner = resolveVehicleType((map["winner"] ?: map["actualWinner"])?.toString().orEmpty())
            ?: return null

        val rawTsMillis = map["timestampMillis"].asLongOrNull()
        val rawFormatted = (map["formattedTimestamp"] ?: map["timestamp"] ?: map["date"])?.toString()
        val parsedTs = when {
            rawTsMillis != null && rawTsMillis > 0L -> rawTsMillis
            !rawFormatted.isNullOrBlank() -> RaceLogImporter.parseTimestampToMillis(rawFormatted)?.millis
                ?: fallbackTimestampMillis
            else -> fallbackTimestampMillis
        }
        val formattedTimestamp = if (!rawFormatted.isNullOrBlank()) {
            rawFormatted
        } else {
            formatTimestamp(parsedTs)
        }

        val predictedWinner = (map["predictedWinner"] ?: map["aiPick"])?.toString()
            ?.let { resolveVehicleType(it) }
        val predictedWinPercent = map["predictedWinPercent"].asDoubleOrNull()
        val predictionDetails = map["predictionDetails"]?.toString().orEmpty()
        val hitMissStatus = map["hitMissStatus"]?.toString()?.takeIf { it.isNotBlank() }
            ?: if (predictedWinner != null) {
                if (predictedWinner == winner) "HIT" else "MISS"
            } else {
                "N/A"
            }

        val councilAgreement = map["councilAgreement"]?.toString().orEmpty()
        val councilSummary = map["councilSummary"]?.toString().orEmpty()
        val memberOutcomes = parseMemberOutcomes(map["memberOutcomes"])

        val segmentPercentages = linkedMapOf<TrackType, Double>()
        (map["segmentPercentages"] as? Map<*, *>)?.forEach { (k, v) ->
            val track = k?.toString()?.let { resolveTrackType(it) } ?: return@forEach
            val pct = v.asDoubleOrNull() ?: return@forEach
            if (pct > 0.0) segmentPercentages[track] = pct
        }
        val predictedHiddenTracks = (map["predictedHiddenTracks"] as? List<*>)
            ?.mapNotNull { it?.toString()?.takeIf { s -> s.isNotBlank() } }
            ?: emptyList()
        val hiddenTrackHit: Boolean? = when (val h = map["hiddenTrackHit"]) {
            is Boolean -> h
            is String -> h.toBooleanStrictOrNull()
            else -> null
        }
        val speedSignal = map["speedSignal"]?.toString().orEmpty()
        val effectiveSpeedDetails = map["effectiveSpeedDetails"]?.toString().orEmpty()
        val oddsMap = linkedMapOf<VehicleType, Double>()
        (map["oddsMap"] as? Map<*, *>)?.forEach { (k, v) ->
            val car = k?.toString()?.let { resolveVehicleType(it) } ?: return@forEach
            val odd = v.asDoubleOrNull() ?: return@forEach
            if (odd > 0.0) oddsMap[car] = odd
        }

        return RaceRound(
            id = 0L,
            timestampMillis = parsedTs,
            formattedTimestamp = formattedTimestamp,
            trackType = trackType,
            trackSlot = trackSlot,
            vehicle1 = vehicles[0],
            vehicle2 = vehicles[1],
            vehicle3 = vehicles[2],
            winner = winner,
            predictedWinner = predictedWinner,
            predictedWinPercent = predictedWinPercent,
            predictionDetails = predictionDetails,
            hitMissStatus = hitMissStatus,
            councilAgreement = councilAgreement,
            councilSummary = councilSummary,
            memberOutcomes = memberOutcomes,
            segmentPercentages = segmentPercentages,
            predictedHiddenTracks = predictedHiddenTracks,
            hiddenTrackHit = hiddenTrackHit,
            speedSignal = speedSignal,
            effectiveSpeedDetails = effectiveSpeedDetails,
            oddsMap = oddsMap
        )
    }

    private fun parseMemberOutcomes(raw: Any?): List<CouncilMemberRoundOutcome> {
        val list = raw as? List<*> ?: return emptyList()
        return list.mapNotNull { entry ->
            val m = entry as? Map<*, *> ?: return@mapNotNull null
            val providerId = m["providerId"]?.toString()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val providerLabel = m["providerLabel"]?.toString()?.ifBlank { providerId } ?: providerId
            val modelId = m["modelId"]?.toString().orEmpty()
            val pickedVehicle = m["pickedVehicle"]?.toString()?.takeIf { it.isNotBlank() && it != "null" }
                ?.let { resolveVehicleType(it) }
            val pickedPercent = m["pickedPercent"].asDoubleOrNull() ?: 0.0
            val statusLabel = m["statusLabel"]?.toString()?.ifBlank { "ACTIVE" } ?: "ACTIVE"
            val hitMissStatus = m["hitMissStatus"]?.toString()?.ifBlank { "N/A" } ?: "N/A"
            CouncilMemberRoundOutcome(
                providerId = providerId,
                providerLabel = providerLabel,
                modelId = modelId,
                pickedVehicle = pickedVehicle,
                pickedPercent = pickedPercent,
                statusLabel = statusLabel,
                hitMissStatus = hitMissStatus
            )
        }
    }

    private fun StringBuilder.appendMemberOutcomesArray(outcomes: List<CouncilMemberRoundOutcome>) {
        if (outcomes.isEmpty()) {
            append("[]")
            return
        }
        append("[\n")
        outcomes.forEachIndexed { idx, item ->
            val comma = if (idx < outcomes.lastIndex) "," else ""
            append("        { ")
            append("\"providerId\": \""); appendEscapedJson(item.providerId); append("\", ")
            append("\"providerLabel\": \""); appendEscapedJson(item.providerLabel); append("\", ")
            append("\"modelId\": \""); appendEscapedJson(item.modelId); append("\", ")
            val pickVal = item.pickedVehicle?.name
            if (pickVal != null) {
                append("\"pickedVehicle\": \""); appendEscapedJson(pickVal); append("\", ")
            } else {
                append("\"pickedVehicle\": null, ")
            }
            append("\"pickedPercent\": ").append(item.pickedPercent).append(", ")
            append("\"statusLabel\": \""); appendEscapedJson(item.statusLabel); append("\", ")
            append("\"hitMissStatus\": \""); appendEscapedJson(item.hitMissStatus); append("\"")
            append(" }$comma\n")
        }
        append("      ]")
    }

    private fun resolveTrackType(raw: String): TrackType? {
        val clean = raw.trim().uppercase(Locale.US)
        TrackType.entries.firstOrNull { it.name == clean }?.let { return it }
        return FuzzyMatcher.extractPrioritizedTrack(raw)?.value ?: FuzzyMatcher.matchTrack(raw)?.value
    }

    private fun resolveVehicleType(raw: String): VehicleType? {
        val clean = raw.trim().uppercase(Locale.US)
        VehicleType.entries.firstOrNull { it.name == clean }?.let { return it }
        return FuzzyMatcher.extractPrioritizedVehicles(raw).firstOrNull()?.value
            ?: FuzzyMatcher.matchVehicle(raw)?.value
    }

    fun formatTimestamp(millis: Long): String {
        return Instant.ofEpochMilli(millis)
            .atZone(ZoneId.systemDefault())
            .format(DISPLAY_TIME_FORMATTER)
    }

    private fun Any?.asDoubleOrNull(): Double? = when (this) {
        is Number -> this.toDouble()
        is String -> this.toDoubleOrNull()
        else -> null
    }

    private fun Any?.asLongOrNull(): Long? = when (this) {
        is Long -> this
        is Number -> this.toLong()
        is String -> this.toLongOrNull()
        else -> null
    }

    private fun Any?.asIntOrNull(): Int? = when (this) {
        is Int -> this
        is Number -> this.toInt()
        is String -> this.toIntOrNull()
        else -> null
    }

    private fun StringBuilder.appendJsonField(
        key: String,
        value: Any?,
        indent: Int,
        comma: Boolean
    ) {
        repeat(indent) { append(' ') }
        append('"')
        appendEscapedJson(key)
        append("\": ")
        when (value) {
            null -> append("null")
            is Boolean, is Int, is Long, is Double -> append(value.toString())
            else -> {
                append('"')
                appendEscapedJson(value.toString())
                append('"')
            }
        }
        if (comma) append(',')
        append('\n')
    }

    private fun StringBuilder.appendEscapedJson(text: String) {
        for (ch in text) {
            when (ch) {
                '\\' -> append("\\\\")
                '"' -> append("\\\"")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                else -> {
                    if (ch.code < 0x20) {
                        append(String.format(Locale.US, "\\u%04x", ch.code))
                    } else {
                        append(ch)
                    }
                }
            }
        }
    }

    private class MiniJsonParser(private val input: String) {
        private var pos = 0

        fun parseValue(): Any? {
            skipWhitespace()
            if (pos >= input.length) throw IllegalArgumentException("Unexpected end of JSON")
            val v = when (val ch = input[pos]) {
                '{' -> parseObject()
                '[' -> parseArray()
                '"' -> parseString()
                't', 'f' -> parseBoolean()
                'n' -> parseNull()
                '-', in '0'..'9' -> parseNumber()
                else -> throw IllegalArgumentException("Unexpected character '$ch' at index $pos")
            }
            return v
        }

        private fun parseObject(): Map<String, Any?> {
            expect('{')
            val map = linkedMapOf<String, Any?>()
            skipWhitespace()
            if (peek() == '}') {
                pos++
                return map
            }
            while (true) {
                skipWhitespace()
                if (peek() != '"') {
                    throw IllegalArgumentException("Expected string key at index $pos")
                }
                val key = parseString()
                skipWhitespace()
                expect(':')
                val value = parseValue()
                map[key] = value
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    '}' -> {
                        pos++
                        return map
                    }
                    else -> throw IllegalArgumentException("Expected ',' or '}' at index $pos")
                }
            }
        }

        private fun parseArray(): List<Any?> {
            expect('[')
            val list = mutableListOf<Any?>()
            skipWhitespace()
            if (peek() == ']') {
                pos++
                return list
            }
            while (true) {
                val value = parseValue()
                list.add(value)
                skipWhitespace()
                when (peek()) {
                    ',' -> pos++
                    ']' -> {
                        pos++
                        return list
                    }
                    else -> throw IllegalArgumentException("Expected ',' or ']' at index $pos")
                }
            }
        }

        private fun parseString(): String {
            expect('"')
            val sb = StringBuilder()
            while (pos < input.length) {
                val ch = input[pos++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (pos >= input.length) throw IllegalArgumentException("Unterminated escape")
                        when (val esc = input[pos++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (pos + 4 > input.length) {
                                    throw IllegalArgumentException("Invalid unicode escape")
                                }
                                val hex = input.substring(pos, pos + 4)
                                val code = hex.toIntOrNull(16)
                                    ?: throw IllegalArgumentException("Invalid unicode hex '$hex'")
                                sb.append(code.toChar())
                                pos += 4
                            }
                            else -> sb.append(esc)
                        }
                    }
                    else -> sb.append(ch)
                }
            }
            throw IllegalArgumentException("Unterminated string literal")
        }

        private fun parseBoolean(): Boolean {
            return if (input.startsWith("true", pos)) {
                pos += 4
                true
            } else if (input.startsWith("false", pos)) {
                pos += 5
                false
            } else {
                throw IllegalArgumentException("Invalid boolean at index $pos")
            }
        }

        private fun parseNull(): Any? {
            if (input.startsWith("null", pos)) {
                pos += 4
                return null
            }
            throw IllegalArgumentException("Invalid null literal at index $pos")
        }

        private fun parseNumber(): Number {
            val start = pos
            if (input[pos] == '-') pos++
            while (pos < input.length && input[pos] in '0'..'9') pos++
            var isFloat = false
            if (pos < input.length && input[pos] == '.') {
                isFloat = true
                pos++
                while (pos < input.length && input[pos] in '0'..'9') pos++
            }
            if (pos < input.length && (input[pos] == 'e' || input[pos] == 'E')) {
                isFloat = true
                pos++
                if (pos < input.length && (input[pos] == '+' || input[pos] == '-')) pos++
                while (pos < input.length && input[pos] in '0'..'9') pos++
            }
            val raw = input.substring(start, pos)
            return if (isFloat) {
                raw.toDoubleOrNull() ?: throw IllegalArgumentException("Invalid number '$raw'")
            } else {
                raw.toLongOrNull() ?: raw.toDoubleOrNull()
                    ?: throw IllegalArgumentException("Invalid number '$raw'")
            }
        }

        private fun skipWhitespace() {
            while (pos < input.length && input[pos].isWhitespace()) {
                pos++
            }
        }

        private fun peek(): Char {
            if (pos >= input.length) throw IllegalArgumentException("Unexpected end of JSON")
            return input[pos]
        }

        private fun expect(expected: Char) {
            if (pos >= input.length || input[pos] != expected) {
                val actual = if (pos < input.length) input[pos].toString() else "EOF"
                throw IllegalArgumentException("Expected '$expected' but found '$actual' at index $pos")
            }
            pos++
        }
    }
}
