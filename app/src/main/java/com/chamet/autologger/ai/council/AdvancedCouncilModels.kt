package com.chamet.autologger.ai.council

import com.chamet.autologger.domain.model.RaceRound
import com.chamet.autologger.domain.model.TrackType
import com.chamet.autologger.domain.model.VehicleType
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * Model 7: ForestBot — Lightweight On-Device Random Forest
 * Trains 19 deterministic bootstrap CART-style decision trees (depth 3, mtry = 4) capturing
 * multi-factor interactions (vehicle + track/slot + lineup position + opponent matchup + terrain edge).
 */
object ForestBotModel : LocalRaceAiModel {
    override val modelId: LocalAiModelId = LocalAiModelId.FOREST_BOT

    private const val NUM_TREES = 19
    private const val MAX_DEPTH = 3
    private const val MIN_LEAF_SIZE = 2
    private const val MAX_TRAINING_ROUNDS = 240
    private const val MTRY = 4
    private const val LEAF_PRIOR_ALPHA = 0.75
    private const val RECENCY_DECAY = 0.99

    // Compact integer feature indices per (round, candidate) sample
    private const val F_CAR = 0
    private const val F_TRACK = 1
    private const val F_SLOT = 2
    private const val F_POS = 3
    private const val F_TRACK_SLOT = 4
    private const val F_OPP_A = 5
    private const val F_OPP_B = 6
    private const val F_AFF_BIN = 7
    private const val F_EDGE_BIN = 8
    private const val NUM_FEATURES = 9

    private data class ForestSample(
        val features: IntArray,
        val label: Double, // 1.0 if winner else 0.0
        val weight: Double
    )

    private sealed class TreeNode {
        data class Leaf(val probability: Double) : TreeNode()
        data class Split(
            val featureIdx: Int,
            val thresholdOrValue: Int,
            val isEqualitySplit: Boolean,
            val left: TreeNode,
            val right: TreeNode
        ) : TreeNode()
    }

    override fun evaluate(ctx: CouncilRaceContext): LocalModelPrediction {
        val trainingRounds = ctx.chronologicalHistory.takeLast(MAX_TRAINING_ROUNDS)
        val totalRounds = trainingRounds.size

        if (totalRounds < 3) {
            val priorRaw = ctx.candidates.map { car ->
                exp(ctx.aiEngine.trackVehicleAffinity(ctx.trackType, car) / 0.25)
            }
            val probs = CouncilProbabilityUtil.normalizeTo100(ctx.candidates, priorRaw)
            val topCar = ctx.candidates.maxByOrNull { probs[it] ?: 0.0 } ?: ctx.candidates.first()
            return LocalModelPrediction(
                modelId = modelId,
                topPick = topCar,
                probabilities = probs,
                confidenceTier = "LOW",
                reason = "RF warming up ($totalRounds/3 rounds) • terrain prior"
            )
        }

        val samples = ArrayList<ForestSample>(totalRounds * 3)
        trainingRounds.forEachIndexed { idx, round ->
            val ageFromNewest = (totalRounds - 1 - idx).toDouble()
            val w = max(0.35, RECENCY_DECAY.pow(ageFromNewest))
            val lineup = round.lineup
            for (pos in lineup.indices) {
                val car = lineup[pos]
                val opps = lineup.filterIndexed { i, _ -> i != pos }
                samples.add(
                    ForestSample(
                        features = extractFeatures(ctx, round.trackType, round.trackSlot, pos, car, opps),
                        label = if (round.winner == car) 1.0 else 0.0,
                        weight = w
                    )
                )
            }
        }

        // Deterministic seed keeps live auto-capture overlay flicker-free
        val seed = 1337L + totalRounds * 31L + ctx.trackType.ordinal * 7L + ctx.trackSlot
        val rng = Random(seed)

        val candidateFeatures = ctx.candidates.mapIndexed { pos, car ->
            val opps = ctx.candidates.filterIndexed { i, _ -> i != pos }
            extractFeatures(ctx, ctx.trackType, ctx.trackSlot, pos, car, opps)
        }

        val treeVoteSums = DoubleArray(ctx.candidates.size)
        val treeWinVotes = IntArray(ctx.candidates.size)

        repeat(NUM_TREES) {
            val bootstrap = ArrayList<ForestSample>(samples.size)
            repeat(samples.size) {
                bootstrap.add(samples[rng.nextInt(samples.size)])
            }
            val tree = buildTree(bootstrap, depth = 0, rng = rng)

            var bestIdx = 0
            var bestP = -1.0
            for (cIdx in candidateFeatures.indices) {
                val p = predictTree(tree, candidateFeatures[cIdx])
                treeVoteSums[cIdx] += p
                if (p > bestP) {
                    bestP = p
                    bestIdx = cIdx
                }
            }
            treeWinVotes[bestIdx]++
        }

        val meanForestScores = DoubleArray(ctx.candidates.size) { cIdx ->
            val treeMean = treeVoteSums[cIdx] / NUM_TREES
            val car = ctx.candidates[cIdx]
            val prior = ctx.aiEngine.trackVehicleAffinity(ctx.trackType, car)
            // Shrink gently toward terrain prior when dataset is small
            val priorWeight = (6.0 / (totalRounds + 6.0)).coerceIn(0.08, 0.55)
            (1.0 - priorWeight) * treeMean + priorWeight * (0.20 + 0.30 * prior)
        }

        val maxS = meanForestScores.maxOrNull() ?: 0.333
        val expVals = meanForestScores.map { exp((it - maxS) / 0.14) }
        val probs = CouncilProbabilityUtil.normalizeTo100(ctx.candidates, expVals)
        val topIdx = ctx.candidates.indices.maxByOrNull { probs[ctx.candidates[it]] ?: 0.0 } ?: 0
        val topCar = ctx.candidates[topIdx]
        val topVotes = treeWinVotes[topIdx]

        val sortedVals = probs.values.sortedDescending()
        val margin = (sortedVals.getOrNull(0) ?: 0.0) - (sortedVals.getOrNull(1) ?: 0.0)
        val conf = when {
            totalRounds >= 15 && topVotes >= 13 && margin >= 10.0 -> "HIGH"
            totalRounds >= 8 && topVotes >= 10 && margin >= 5.0 -> "MEDIUM"
            else -> "LOW"
        }

        val reason = "RF $topVotes/$NUM_TREES trees pick ${topCar.name} (${totalRounds}r fit)"
        return LocalModelPrediction(
            modelId = modelId,
            topPick = topCar,
            probabilities = probs,
            confidenceTier = conf,
            reason = reason
        )
    }

    private fun extractFeatures(
        ctx: CouncilRaceContext,
        track: TrackType,
        slot: Int,
        pos: Int,
        car: VehicleType,
        opponents: List<VehicleType>
    ): IntArray {
        val safeSlot = slot.coerceIn(1, 3)
        val oppIds = opponents.map { it.ordinal }.sorted()
        val oppA = oppIds.getOrElse(0) { -1 }
        val oppB = oppIds.getOrElse(1) { -1 }
        val carAff = ctx.aiEngine.trackVehicleAffinity(track, car)
        val oppAvgAff = if (opponents.isNotEmpty()) {
            opponents.map { ctx.aiEngine.trackVehicleAffinity(track, it) }.average()
        } else {
            0.5
        }
        val affBin = (carAff * 5.0).roundToInt().coerceIn(0, 5)
        val edgeBin = (((carAff - oppAvgAff) + 0.6) * 5.0).roundToInt().coerceIn(0, 6)

        return intArrayOf(
            car.ordinal,
            track.ordinal,
            safeSlot - 1,
            pos.coerceIn(0, 2),
            track.ordinal * 3 + (safeSlot - 1),
            oppA,
            oppB,
            affBin,
            edgeBin
        )
    }

    private fun buildTree(
        samples: List<ForestSample>,
        depth: Int,
        rng: Random
    ): TreeNode {
        var totalW = 0.0
        var posW = 0.0
        for (s in samples) {
            totalW += s.weight
            posW += s.weight * s.label
        }
        val leafProb = (posW + LEAF_PRIOR_ALPHA * 0.333) / (totalW + LEAF_PRIOR_ALPHA)

        if (depth >= MAX_DEPTH || samples.size <= MIN_LEAF_SIZE * 2 || posW <= 1e-6 || posW >= totalW - 1e-6) {
            return TreeNode.Leaf(leafProb)
        }

        val parentGini = gini(posW, totalW)
        val featurePool = IntArray(NUM_FEATURES) { it }
        // Partial Fisher-Yates shuffle to sample MTRY distinct features
        for (i in 0 until MTRY) {
            val swapIdx = i + rng.nextInt(NUM_FEATURES - i)
            val tmp = featurePool[i]
            featurePool[i] = featurePool[swapIdx]
            featurePool[swapIdx] = tmp
        }

        var bestGain = 1e-5
        var bestFeature = -1
        var bestVal = 0
        var bestIsEq = true

        for (fi in 0 until MTRY) {
            val f = featurePool[fi]
            val isEqSplit = (f != F_AFF_BIN && f != F_EDGE_BIN)
            // Collect distinct candidate split values (bounded and tiny: max 18 values)
            val seen = BooleanArray(20)
            for (s in samples) {
                val v = s.features[f]
                if (v in 0..19) seen[v] = true
            }
            for (v in 0..19) {
                if (!seen[v]) continue
                var leftW = 0.0
                var leftPos = 0.0
                var leftCount = 0
                for (s in samples) {
                    val goLeft = if (isEqSplit) s.features[f] == v else s.features[f] <= v
                    if (goLeft) {
                        leftW += s.weight
                        leftPos += s.weight * s.label
                        leftCount++
                    }
                }
                val rightCount = samples.size - leftCount
                if (leftCount < MIN_LEAF_SIZE || rightCount < MIN_LEAF_SIZE) continue
                val rightW = totalW - leftW
                if (leftW <= 1e-6 || rightW <= 1e-6) continue
                val rightPos = posW - leftPos
                val weightedChildGini =
                    (leftW / totalW) * gini(leftPos, leftW) +
                        (rightW / totalW) * gini(rightPos, rightW)
                val gain = parentGini - weightedChildGini
                if (gain > bestGain) {
                    bestGain = gain
                    bestFeature = f
                    bestVal = v
                    bestIsEq = isEqSplit
                }
            }
        }

        if (bestFeature < 0) {
            return TreeNode.Leaf(leafProb)
        }

        val leftList = ArrayList<ForestSample>(samples.size)
        val rightList = ArrayList<ForestSample>(samples.size)
        for (s in samples) {
            val goLeft = if (bestIsEq) s.features[bestFeature] == bestVal else s.features[bestFeature] <= bestVal
            if (goLeft) leftList.add(s) else rightList.add(s)
        }

        if (leftList.size < MIN_LEAF_SIZE || rightList.size < MIN_LEAF_SIZE) {
            return TreeNode.Leaf(leafProb)
        }

        return TreeNode.Split(
            featureIdx = bestFeature,
            thresholdOrValue = bestVal,
            isEqualitySplit = bestIsEq,
            left = buildTree(leftList, depth + 1, rng),
            right = buildTree(rightList, depth + 1, rng)
        )
    }

    private fun predictTree(node: TreeNode, features: IntArray): Double {
        var cur = node
        while (cur is TreeNode.Split) {
            val goLeft = if (cur.isEqualitySplit) {
                features[cur.featureIdx] == cur.thresholdOrValue
            } else {
                features[cur.featureIdx] <= cur.thresholdOrValue
            }
            cur = if (goLeft) cur.left else cur.right
        }
        return (cur as TreeNode.Leaf).probability
    }

    private fun gini(posW: Double, totalW: Double): Double {
        if (totalW <= 1e-9) return 0.0
        val p = (posW / totalW).coerceIn(0.0, 1.0)
        return 1.0 - p * p - (1.0 - p) * (1.0 - p)
    }
}

/**
 * Model 8: BoostBot — Gradient Boosted Decision Stumps (LogitBoost / AdaBoost-style residual focus)
 * Sequentially fits shallow binary decision stumps where misclassified hard rounds receive
 * exponentially higher gradient residuals `r = y - p`.
 */
object BoostBotModel : LocalRaceAiModel {
    override val modelId: LocalAiModelId = LocalAiModelId.BOOST_BOT

    private const val MAX_STUMPS = 16
    private const val LEARNING_RATE = 0.42
    private const val REG_LAMBDA = 2.5
    private const val MAX_TRAINING_ROUNDS = 200
    private const val BASE_LOG_ODDS = -0.693147 // ln(1/2) => p = 1/3

    private data class StumpRule(
        val id: Int,
        val label: String,
        val matches: (track: TrackType, slot: Int, pos: Int, car: VehicleType, opps: List<VehicleType>, affEdge: Double) -> Boolean
    )

    private data class FittedStump(
        val rule: StumpRule,
        val trueStep: Double,
        val falseStep: Double
    )

    private data class BoostSample(
        val track: TrackType,
        val slot: Int,
        val pos: Int,
        val car: VehicleType,
        val opps: List<VehicleType>,
        val affEdge: Double,
        val y: Double,
        val baseWeight: Double,
        val activeRuleIds: IntArray
    )

    override fun evaluate(ctx: CouncilRaceContext): LocalModelPrediction {
        val trainingRounds = ctx.chronologicalHistory.takeLast(MAX_TRAINING_ROUNDS)
        val nRounds = trainingRounds.size

        if (nRounds < 4) {
            val raw = ctx.candidates.map { car ->
                exp(ctx.aiEngine.trackVehicleAffinity(ctx.trackType, car) / 0.25)
            }
            val probs = CouncilProbabilityUtil.normalizeTo100(ctx.candidates, raw)
            val topCar = ctx.candidates.maxByOrNull { probs[it] ?: 0.0 } ?: ctx.candidates.first()
            return LocalModelPrediction(
                modelId = modelId,
                topPick = topCar,
                probabilities = probs,
                confidenceTier = "LOW",
                reason = "Boost warming up ($nRounds/4 rounds) • affinity prior"
            )
        }

        val rules = buildRuleLibrary(ctx)
        val samples = ArrayList<BoostSample>(nRounds * 3)
        trainingRounds.forEachIndexed { idx, r ->
            val age = (nRounds - 1 - idx).toDouble()
            val w = max(0.35, 0.99.pow(age))
            val lineup = r.lineup
            for (pos in lineup.indices) {
                val car = lineup[pos]
                val opps = lineup.filterIndexed { i, _ -> i != pos }
                val affEdge = computeAffinityEdge(ctx, r.trackType, car, opps)
                val active = rules.filter { it.matches(r.trackType, r.trackSlot, pos, car, opps, affEdge) }
                    .map { it.id }
                    .toIntArray()
                samples.add(
                    BoostSample(
                        track = r.trackType,
                        slot = r.trackSlot,
                        pos = pos,
                        car = car,
                        opps = opps,
                        affEdge = affEdge,
                        y = if (r.winner == car) 1.0 else 0.0,
                        baseWeight = w,
                        activeRuleIds = active
                    )
                )
            }
        }

        val nSamples = samples.size
        val margins = DoubleArray(nSamples) { BASE_LOG_ODDS }
        val fittedStumps = ArrayList<FittedStump>(MAX_STUMPS)
        val ruleHitCounts = IntArray(rules.size)
        val numRules = rules.size

        // Reuse accumulators across boosting rounds for speed
        val gradTrue = DoubleArray(numRules)
        val hessTrue = DoubleArray(numRules)

        var hardSampleCountLast = 0
        repeat(MAX_STUMPS) {
            var totalGrad = 0.0
            var totalHess = 0.0
            var hardCount = 0
            gradTrue.fill(0.0)
            hessTrue.fill(0.0)

            for (i in 0 until nSamples) {
                val s = samples[i]
                val p = sigmoid(margins[i])
                val resid = s.y - p
                if (abs(resid) >= 0.55) hardCount++
                val g = s.baseWeight * resid
                val h = s.baseWeight * max(0.05, p * (1.0 - p))
                totalGrad += g
                totalHess += h
                val active = s.activeRuleIds
                for (rid in active) {
                    gradTrue[rid] += g
                    hessTrue[rid] += h
                }
            }
            hardSampleCountLast = hardCount

            val baseScore = (totalGrad * totalGrad) / (totalHess + REG_LAMBDA)
            var bestRuleIdx = -1
            var bestGain = 0.02
            var bestTrueStep = 0.0
            var bestFalseStep = 0.0

            for (rid in 0 until numRules) {
                val gt = gradTrue[rid]
                val ht = hessTrue[rid]
                val gf = totalGrad - gt
                val hf = totalHess - ht
                if (ht < 0.25 || hf < 0.25) continue
                val gain = (gt * gt) / (ht + REG_LAMBDA) +
                    (gf * gf) / (hf + REG_LAMBDA) -
                    baseScore
                // Slight penalty for reusing identical stump repeatedly so boosting diversifies
                val adjustedGain = gain * (1.0 / (1.0 + 0.12 * ruleHitCounts[rid]))
                if (adjustedGain > bestGain) {
                    bestGain = adjustedGain
                    bestRuleIdx = rid
                    bestTrueStep = (gt / (ht + REG_LAMBDA)).coerceIn(-1.6, 1.6) * LEARNING_RATE
                    bestFalseStep = (gf / (hf + REG_LAMBDA)).coerceIn(-1.6, 1.6) * LEARNING_RATE
                }
            }

            if (bestRuleIdx < 0) return@repeat

            ruleHitCounts[bestRuleIdx]++
            val chosenRule = rules[bestRuleIdx]
            fittedStumps.add(FittedStump(chosenRule, bestTrueStep, bestFalseStep))

            for (i in 0 until nSamples) {
                val isMatch = samples[i].activeRuleIds.contains(bestRuleIdx)
                margins[i] += if (isMatch) bestTrueStep else bestFalseStep
            }
        }

        // Predict log-odds for each candidate in the current lineup
        val candidateLogits = DoubleArray(ctx.candidates.size) { pos ->
            val car = ctx.candidates[pos]
            val opps = ctx.candidates.filterIndexed { i, _ -> i != pos }
            val affEdge = computeAffinityEdge(ctx, ctx.trackType, car, opps)
            var logit = BASE_LOG_ODDS
            for (stump in fittedStumps) {
                val m = stump.rule.matches(ctx.trackType, ctx.trackSlot, pos, car, opps, affEdge)
                logit += if (m) stump.trueStep else stump.falseStep
            }
            logit
        }

        val maxLogit = candidateLogits.maxOrNull() ?: 0.0
        val expScores = candidateLogits.map { exp((it - maxLogit) / 0.85) }
        val probs = CouncilProbabilityUtil.normalizeTo100(ctx.candidates, expScores)
        val topCar = ctx.candidates.maxByOrNull { probs[it] ?: 0.0 } ?: ctx.candidates.first()

        val sortedVals = probs.values.sortedDescending()
        val margin = (sortedVals.getOrNull(0) ?: 0.0) - (sortedVals.getOrNull(1) ?: 0.0)
        val conf = when {
            nRounds >= 15 && fittedStumps.size >= 8 && margin >= 10.0 -> "HIGH"
            nRounds >= 8 && fittedStumps.size >= 4 && margin >= 5.0 -> "MEDIUM"
            else -> "LOW"
        }

        val topFeatureLabel = fittedStumps
            .groupingBy { it.rule.label }
            .eachCount()
            .maxByOrNull { it.value }
            ?.key ?: "affinity"
        val hardRoundsApprox = (hardSampleCountLast + 1) / 2
        val reason = "${fittedStumps.size} stumps • Focus: ${hardRoundsApprox}h ($topFeatureLabel)"

        return LocalModelPrediction(
            modelId = modelId,
            topPick = topCar,
            probabilities = probs,
            confidenceTier = conf,
            reason = reason
        )
    }

    private fun buildRuleLibrary(ctx: CouncilRaceContext): List<StumpRule> {
        val list = ArrayList<StumpRule>(32)
        var id = 0
        fun add(
            label: String,
            predicate: (TrackType, Int, Int, VehicleType, List<VehicleType>, Double) -> Boolean
        ) {
            list.add(StumpRule(id++, label, predicate))
        }

        // Focused rules relevant to active matchup + general terrain/position/car rules
        for (car in ctx.candidates) {
            add("Car=${car.name}") { _, _, _, c, _, _ -> c == car }
            add("${ctx.trackType.name}+${car.name}") { t, _, _, c, _, _ -> t == ctx.trackType && c == car }
            add("S${ctx.trackSlot}+${car.name}") { _, s, _, c, _, _ -> s == ctx.trackSlot && c == car }
            add("${ctx.trackType.name}S${ctx.trackSlot}+${car.name}") { t, s, _, c, _, _ ->
                t == ctx.trackType && s == ctx.trackSlot && c == car
            }
            for (opp in ctx.candidates) {
                if (opp != car) {
                    add("${car.name}>${opp.name}") { _, _, _, c, os, _ -> c == car && opp in os }
                }
            }
        }
        for (pos in 0..2) {
            add("Pos${pos + 1}") { _, _, p, _, _, _ -> p == pos }
        }
        add("Aff+12%") { _, _, _, _, _, edge -> edge >= 0.12 }
        add("Aff+25%") { _, _, _, _, _, edge -> edge >= 0.25 }
        add("Aff-12%") { _, _, _, _, _, edge -> edge <= -0.12 }
        return list
    }

    private fun computeAffinityEdge(
        ctx: CouncilRaceContext,
        track: TrackType,
        car: VehicleType,
        opponents: List<VehicleType>
    ): Double {
        val carAff = ctx.aiEngine.trackVehicleAffinity(track, car)
        val oppAvg = if (opponents.isNotEmpty()) {
            opponents.map { ctx.aiEngine.trackVehicleAffinity(track, it) }.average()
        } else {
            0.5
        }
        return carAff - oppAvg
    }

    private fun sigmoid(x: Double): Double {
        val z = x.coerceIn(-12.0, 12.0)
        return 1.0 / (1.0 + exp(-z))
    }
}

/**
 * Model 9: ThompsonBot — Discounted Beta-Binomial Thompson Sampling Bandit
 * Tracks hierarchical Beta(α, β) posteriors per (track, slot, vehicle), (track, vehicle),
 * and global vehicle with exponential forgetting for concept drift, then performs deterministic
 * multi-draw Beta sampling to quantify uncertainty cleanly.
 */
object ThompsonBotModel : LocalRaceAiModel {
    override val modelId: LocalAiModelId = LocalAiModelId.THOMPSON_BOT

    private const val DISCOUNT_GLOBAL = 0.985
    private const val DISCOUNT_TRACK = 0.975
    private const val DISCOUNT_EXACT = 0.960
    private const val NUM_DRAWS = 64

    private data class BetaParam(var alpha: Double, var beta: Double) {
        val effectiveN: Double get() = (alpha + beta - 2.0).coerceAtLeast(0.0)
        val mean: Double get() = alpha / (alpha + beta)
    }

    override fun evaluate(ctx: CouncilRaceContext): LocalModelPrediction {
        val slot = ctx.trackSlot.coerceIn(1, 3)

        // Initialize weakly informative Beta priors informed by terrain affinity
        val globalBetas = LinkedHashMap<VehicleType, BetaParam>()
        val trackBetas = LinkedHashMap<VehicleType, BetaParam>()
        val exactBetas = LinkedHashMap<VehicleType, BetaParam>()

        for (car in ctx.candidates) {
            val aff = ctx.aiEngine.trackVehicleAffinity(ctx.trackType, car)
            val priorP = (0.20 + 0.26 * aff).coerceIn(0.18, 0.48)
            val strength = 3.0
            globalBetas[car] = BetaParam(1.0 + priorP * 2.0, 1.0 + (1.0 - priorP) * 2.0)
            trackBetas[car] = BetaParam(priorP * strength, (1.0 - priorP) * strength)
            exactBetas[car] = BetaParam(priorP * 2.4, (1.0 - priorP) * 2.4)
        }

        // Chronological discounted updates so recent outcomes outweigh stale regimes
        for (r in ctx.chronologicalHistory) {
            for (car in ctx.candidates) {
                if (car !in r.lineup) continue
                val won = r.winner == car

                val g = globalBetas[car]!!
                g.alpha = 1.0 + (g.alpha - 1.0) * DISCOUNT_GLOBAL + if (won) 1.0 else 0.0
                g.beta = 1.0 + (g.beta - 1.0) * DISCOUNT_GLOBAL + if (won) 0.0 else 1.0

                if (r.trackType == ctx.trackType) {
                    val t = trackBetas[car]!!
                    t.alpha = 1.0 + (t.alpha - 1.0) * DISCOUNT_TRACK + if (won) 1.0 else 0.0
                    t.beta = 1.0 + (t.beta - 1.0) * DISCOUNT_TRACK + if (won) 0.0 else 1.0

                    if (r.trackSlot == slot) {
                        val e = exactBetas[car]!!
                        e.alpha = 1.0 + (e.alpha - 1.0) * DISCOUNT_EXACT + if (won) 1.0 else 0.0
                        e.beta = 1.0 + (e.beta - 1.0) * DISCOUNT_EXACT + if (won) 0.0 else 1.0
                    }
                }
            }
        }

        // Combine hierarchical Beta posteriors into a single effective Beta(α, β) per candidate
        val effectiveBetas = ctx.candidates.associateWith { car ->
            val g = globalBetas[car]!!
            val t = trackBetas[car]!!
            val e = exactBetas[car]!!
            val alpha = 0.25 * g.alpha + 0.40 * t.alpha + 0.55 * e.alpha
            val beta = 0.25 * g.beta + 0.40 * t.beta + 0.55 * e.beta
            BetaParam(alpha.coerceAtLeast(0.5), beta.coerceAtLeast(0.5))
        }

        // Deterministic Thompson Sampling draws
        val seed = 9001L + ctx.chronologicalHistory.size * 17L + ctx.trackType.ordinal * 13L + slot * 5L
        val rng = Random(seed)
        val winCounts = DoubleArray(ctx.candidates.size)

        repeat(NUM_DRAWS) {
            var bestIdx = 0
            var bestSample = -1.0
            ctx.candidates.forEachIndexed { idx, car ->
                val bp = effectiveBetas[car]!!
                val sample = sampleBeta(bp.alpha, bp.beta, rng)
                if (sample > bestSample) {
                    bestSample = sample
                    bestIdx = idx
                }
            }
            winCounts[bestIdx] += 1.0
        }

        // Blend MC Thompson win-share with posterior mean for smooth calibrated percentages
        val blendedRaw = ctx.candidates.mapIndexed { idx, car ->
            val tsRate = (winCounts[idx] + 0.5) / (NUM_DRAWS + 1.5)
            val meanRate = effectiveBetas[car]!!.mean
            0.70 * tsRate + 0.30 * meanRate
        }
        val probs = CouncilProbabilityUtil.normalizeTo100(ctx.candidates, blendedRaw)
        val topCar = ctx.candidates.maxByOrNull { probs[it] ?: 0.0 } ?: ctx.candidates.first()
        val topBeta = effectiveBetas[topCar]!!
        val topN = exactBetas[topCar]!!.effectiveN + trackBetas[topCar]!!.effectiveN

        val sortedVals = probs.values.sortedDescending()
        val margin = (sortedVals.getOrNull(0) ?: 0.0) - (sortedVals.getOrNull(1) ?: 0.0)
        val conf = when {
            topN >= 8.0 && margin >= 14.0 -> "HIGH"
            topN >= 3.0 && margin >= 6.0 -> "MEDIUM"
            else -> "LOW"
        }

        val reason = String.format(
            Locale.US,
            "TS Beta(%.1f,%.1f) • n≈%.1f",
            topBeta.alpha,
            topBeta.beta,
            topN
        )

        return LocalModelPrediction(
            modelId = modelId,
            topPick = topCar,
            probabilities = probs,
            confidenceTier = conf,
            reason = reason
        )
    }

    private fun sampleBeta(alpha: Double, beta: Double, rng: Random): Double {
        val x = sampleGamma(alpha, rng)
        val y = sampleGamma(beta, rng)
        val denom = x + y
        return if (denom <= 1e-12) 0.5 else (x / denom).coerceIn(0.0, 1.0)
    }

    /** Marsaglia & Tsang's method for Gamma(shape, 1.0). */
    private fun sampleGamma(shape: Double, rng: Random): Double {
        if (shape < 1.0) {
            val u = rng.nextDouble().coerceAtLeast(1e-12)
            return sampleGamma(shape + 1.0, rng) * u.pow(1.0 / shape)
        }
        val d = shape - 1.0 / 3.0
        val c = 1.0 / sqrt(9.0 * d)
        repeat(40) {
            val z = nextGaussian(rng)
            val v = (1.0 + c * z)
            if (v <= 0.0) return@repeat
            val v3 = v * v * v
            val u = rng.nextDouble().coerceAtLeast(1e-12)
            if (u < 1.0 - 0.0331 * (z * z) * (z * z)) {
                return d * v3
            }
            if (ln(u) < 0.5 * z * z + d * (1.0 - v3 + ln(v3))) {
                return d * v3
            }
        }
        return d.coerceAtLeast(0.01)
    }

    private fun nextGaussian(rng: Random): Double {
        val u1 = rng.nextDouble().coerceAtLeast(1e-12)
        val u2 = rng.nextDouble()
        return sqrt(-2.0 * ln(u1)) * kotlin.math.cos(2.0 * Math.PI * u2)
    }
}

/**
 * Model 10: PlackettBot — Bradley-Terry / Plackett-Luce Multi-Way Latent Strength Model
 * Fits global vehicle strength θ_v and L2-regularized track residual strength δ_{t,v} via
 * recency-weighted multinomial logit gradient ascent, outputting calibrated 3-car softmax odds.
 */
object PlackettBotModel : LocalRaceAiModel {
    override val modelId: LocalAiModelId = LocalAiModelId.PLACKETT_BOT

    private const val MAX_ROUNDS = 260
    private const val EPOCHS = 18
    private const val LEARNING_RATE = 0.22
    private const val L2_GLOBAL = 0.04
    private const val L2_TRACK = 0.14
    private const val RECENCY_DECAY = 0.992

    override fun evaluate(ctx: CouncilRaceContext): LocalModelPrediction {
        val numCars = VehicleType.entries.size
        val numTracks = TrackType.entries.size
        val theta = DoubleArray(numCars)
        val delta = Array(numTracks) { DoubleArray(numCars) }

        // Soft terrain-affinity initialization so unseen pairs retain sensible latent ordering
        for (v in VehicleType.entries) {
            theta[v.ordinal] = (v.baseScore - 0.59) * 2.0
            for (t in TrackType.entries) {
                delta[t.ordinal][v.ordinal] = (ctx.aiEngine.trackVehicleAffinity(t, v) - 0.58) * 1.1
            }
        }

        val trainingRounds = ctx.chronologicalHistory.takeLast(MAX_ROUNDS)
        val n = trainingRounds.size

        if (n > 0) {
            val gTheta = DoubleArray(numCars)
            val gDelta = Array(numTracks) { DoubleArray(numCars) }

            repeat(EPOCHS) { epoch ->
                gTheta.fill(0.0)
                for (t in 0 until numTracks) gDelta[t].fill(0.0)

                val stepLr = LEARNING_RATE / (1.0 + 0.08 * epoch)

                trainingRounds.forEachIndexed { idx, r ->
                    val lineup = r.lineup
                    if (lineup.size < 2 || r.winner !in lineup) return@forEachIndexed
                    val age = (n - 1 - idx).toDouble()
                    val w = max(0.30, RECENCY_DECAY.pow(age))
                    val tIdx = r.trackType.ordinal

                    val scores = DoubleArray(lineup.size) { i ->
                        val vIdx = lineup[i].ordinal
                        theta[vIdx] + delta[tIdx][vIdx]
                    }
                    val maxS = scores.maxOrNull() ?: 0.0
                    val expS = DoubleArray(lineup.size) { i -> exp(scores[i] - maxS) }
                    val sumExp = expS.sum().coerceAtLeast(1e-9)

                    for (i in lineup.indices) {
                        val vIdx = lineup[i].ordinal
                        val p = expS[i] / sumExp
                        val y = if (lineup[i] == r.winner) 1.0 else 0.0
                        val grad = w * (y - p)
                        gTheta[vIdx] += grad
                        gDelta[tIdx][vIdx] += grad
                    }
                }

                // Apply L2-regularized gradient ascent update normalized gently by batch size
                val norm = max(4.0, n / 8.0)
                for (v in 0 until numCars) {
                    theta[v] = (theta[v] + stepLr * (gTheta[v] / norm - L2_GLOBAL * theta[v]))
                        .coerceIn(-3.0, 3.0)
                    for (t in 0 until numTracks) {
                        delta[t][v] = (delta[t][v] + stepLr * (gDelta[t][v] / norm - L2_TRACK * delta[t][v]))
                            .coerceIn(-2.5, 2.5)
                    }
                }
            }
        }

        val trackIdx = ctx.trackType.ordinal
        val candidateStrengths = ctx.candidates.associateWith { car ->
            theta[car.ordinal] + delta[trackIdx][car.ordinal]
        }
        val maxStrength = candidateStrengths.values.maxOrNull() ?: 0.0
        val expVals = ctx.candidates.map { car ->
            exp((candidateStrengths[car] ?: maxStrength) - maxStrength)
        }
        val probs = CouncilProbabilityUtil.normalizeTo100(ctx.candidates, expVals)
        val topCar = ctx.candidates.maxByOrNull { probs[it] ?: 0.0 } ?: ctx.candidates.first()
        val topS = candidateStrengths[topCar] ?: 0.0
        val oppAvgS = ctx.candidates.filter { it != topCar }
            .map { candidateStrengths[it] ?: 0.0 }
            .average()
            .takeIf { !it.isNaN() } ?: 0.0
        val edge = topS - oppAvgS

        val sortedVals = probs.values.sortedDescending()
        val margin = (sortedVals.getOrNull(0) ?: 0.0) - (sortedVals.getOrNull(1) ?: 0.0)
        val conf = when {
            n >= 14 && margin >= 12.0 && edge >= 0.40 -> "HIGH"
            n >= 6 && margin >= 5.0 -> "MEDIUM"
            else -> "LOW"
        }

        val sign = if (edge >= 0) "+" else ""
        val reason = String.format(
            Locale.US,
            "PL latent %s%.2f vs field (%dr)",
            sign,
            edge,
            n
        )

        return LocalModelPrediction(
            modelId = modelId,
            topPick = topCar,
            probabilities = probs,
            confidenceTier = conf,
            reason = reason
        )
    }
}

/**
 * Model 11: MarkovBot — Order-1 & Order-2 Sequence Transition Analyzer
 * Learns conditional transitions from the previous 1–2 rounds' winner, track, slot, and
 * winning lineup position to capture cyclic rotation or repeat-streak patterns.
 */
object MarkovBotModel : LocalRaceAiModel {
    override val modelId: LocalAiModelId = LocalAiModelId.MARKOV_BOT

    private const val LAPLACE_ALPHA = 1.0

    override fun evaluate(ctx: CouncilRaceContext): LocalModelPrediction {
        val hist = ctx.chronologicalHistory
        val n = hist.size

        if (n < 2) {
            val equal = CouncilProbabilityUtil.normalizeTo100(
                ctx.candidates,
                ctx.candidates.map { 1.0 }
            )
            return LocalModelPrediction(
                modelId = modelId,
                topPick = ctx.candidates.first(),
                probabilities = equal,
                confidenceTier = "LOW",
                reason = "Need 2+ logged rounds for Markov transitions"
            )
        }

        val prev1 = hist[n - 1]
        val prev2 = if (n >= 2) hist[n - 2] else null
        val prev1WinPos = prev1.lineup.indexOf(prev1.winner)

        // Counters across historical consecutive pairs/triples
        val o1WinApps = DoubleArray(ctx.candidates.size)
        val o1WinHits = DoubleArray(ctx.candidates.size)

        val o2WinApps = DoubleArray(ctx.candidates.size)
        val o2WinHits = DoubleArray(ctx.candidates.size)

        val prevTrackToWinApps = DoubleArray(ctx.candidates.size)
        val prevTrackToWinHits = DoubleArray(ctx.candidates.size)

        val posTransApps = DoubleArray(ctx.candidates.size)
        val posTransHits = DoubleArray(ctx.candidates.size)

        var repeatChecks = 0
        var repeatHits = 0
        var o1MatchesTotal = 0
        var o2MatchesTotal = 0

        for (i in 1 until n) {
            val rPrev1 = hist[i - 1]
            val rCur = hist[i]
            val rPrev2 = if (i >= 2) hist[i - 2] else null

            val decay = max(0.35, 0.985.pow((n - 1 - i).toDouble()))

            if (rPrev1.winner == rCur.winner && rPrev1.winner in rCur.lineup) {
                repeatHits++
            }
            if (rPrev1.winner in rCur.lineup) {
                repeatChecks++
            }

            // Order-1: prev winner == prev1.winner
            if (rPrev1.winner == prev1.winner) {
                o1MatchesTotal++
                ctx.candidates.forEachIndexed { idx, car ->
                    if (car in rCur.lineup) {
                        o1WinApps[idx] += decay
                        if (rCur.winner == car) o1WinHits[idx] += decay
                    }
                }
            }

            // Order-2: (prev2 winner, prev1 winner) exact sequence match
            if (prev2 != null && rPrev2 != null &&
                rPrev2.winner == prev2.winner && rPrev1.winner == prev1.winner
            ) {
                o2MatchesTotal++
                ctx.candidates.forEachIndexed { idx, car ->
                    if (car in rCur.lineup) {
                        o2WinApps[idx] += decay * 1.4
                        if (rCur.winner == car) o2WinHits[idx] += decay * 1.4
                    }
                }
            }

            // Track/Slot transition: (prevTrack, prevSlot) -> next winning car
            if (rPrev1.trackType == prev1.trackType && rPrev1.trackSlot == prev1.trackSlot) {
                ctx.candidates.forEachIndexed { idx, car ->
                    if (car in rCur.lineup) {
                        prevTrackToWinApps[idx] += decay
                        if (rCur.winner == car) prevTrackToWinHits[idx] += decay
                    }
                }
            }

            // Position transition: prevWinPos -> next winning card position
            val histPrevWinPos = rPrev1.lineup.indexOf(rPrev1.winner)
            if (prev1WinPos in 0..2 && histPrevWinPos == prev1WinPos) {
                val histCurWinPos = rCur.lineup.indexOf(rCur.winner)
                ctx.candidates.indices.forEach { idx ->
                    posTransApps[idx] += decay
                    if (histCurWinPos == idx) posTransHits[idx] += decay
                }
            }
        }

        val repeatRate = if (repeatChecks > 0) {
            (repeatHits + 1.0) / (repeatChecks + 3.0)
        } else {
            0.333
        }

        val rawScores = ctx.candidates.mapIndexed { idx, car ->
            val pO1 = (o1WinHits[idx] + LAPLACE_ALPHA * 0.333) / (o1WinApps[idx] + LAPLACE_ALPHA)
            val pO2 = (o2WinHits[idx] + LAPLACE_ALPHA * 0.333) / (o2WinApps[idx] + LAPLACE_ALPHA)
            val pTrackTrans = (prevTrackToWinHits[idx] + 1.2 * 0.333) / (prevTrackToWinApps[idx] + 1.2)
            val pPosTrans = (posTransHits[idx] + 1.5 * 0.333) / (posTransApps[idx] + 1.5)
            val repeatAdj = if (car == prev1.winner) (repeatRate - 0.333) * 0.25 else 0.0

            val wO2 = if (o2MatchesTotal >= 2) 0.28 else 0.12
            val wO1 = if (o1MatchesTotal >= 2) 0.36 else 0.26
            val wTr = 0.22
            val wPos = 1.0 - wO2 - wO1 - wTr
            (wO1 * pO1 + wO2 * pO2 + wTr * pTrackTrans + wPos * pPosTrans + repeatAdj)
                .coerceAtLeast(0.05)
        }

        val maxRaw = rawScores.maxOrNull() ?: 0.333
        val expVals = rawScores.map { exp((it - maxRaw) / 0.15) }
        val probs = CouncilProbabilityUtil.normalizeTo100(ctx.candidates, expVals)
        val topIdx = ctx.candidates.indices.maxByOrNull { probs[ctx.candidates[it]] ?: 0.0 } ?: 0
        val topCar = ctx.candidates[topIdx]

        val sortedVals = probs.values.sortedDescending()
        val margin = (sortedVals.getOrNull(0) ?: 0.0) - (sortedVals.getOrNull(1) ?: 0.0)
        val evidence = o1MatchesTotal + o2MatchesTotal * 2
        val conf = when {
            evidence >= 8 && margin >= 10.0 -> "HIGH"
            evidence >= 3 && margin >= 5.0 -> "MEDIUM"
            else -> "LOW"
        }

        val reason = "After ${prev1.winner.name} (${prev1.trackType.name}S${prev1.trackSlot}): " +
            "O1=${o1MatchesTotal} O2=${o2MatchesTotal} • ${topCar.name}"

        return LocalModelPrediction(
            modelId = modelId,
            topPick = topCar,
            probabilities = probs,
            confidenceTier = conf,
            reason = reason
        )
    }
}
