package com.chamet.autologger.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.chamet.autologger.ChametAutoLoggerApp
import com.chamet.autologger.data.importdata.BackupJsonCodec
import com.chamet.autologger.data.importdata.BackupParseResult
import com.chamet.autologger.data.importdata.RaceLogImporter
import com.chamet.autologger.databinding.DialogImportDataBinding
import com.chamet.autologger.databinding.DialogRestoreJsonBinding
import com.chamet.autologger.databinding.FragmentHistoryBinding
import com.chamet.autologger.domain.model.AiBrainState
import com.chamet.autologger.domain.model.Lucky28BrainState
import com.chamet.autologger.domain.model.Lucky28Round
import com.chamet.autologger.domain.model.RaceRound
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class HistoryFragment : Fragment() {

    private var _binding: FragmentHistoryBinding? = null
    private val binding get() = _binding!!

    private val app: ChametAutoLoggerApp
        get() = requireActivity().application as ChametAutoLoggerApp

    private var currentRounds: List<RaceRound> = emptyList()
    private var currentBrain: AiBrainState = AiBrainState()
    private var currentLucky28Rounds: List<Lucky28Round> = emptyList()
    private var currentLucky28Brain: Lucky28BrainState = Lucky28BrainState()
    private lateinit var adapter: HistoryAdapter

    private var activeImportEditText: TextInputEditText? = null
    private var activeRestoreEditText: TextInputEditText? = null
    private var pendingExportJsonContent: String? = null

    private val pickImportFileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        viewLifecycleOwner.lifecycleScope.launch {
            val content = readTextFromUri(uri)
            if (content == null) {
                Toast.makeText(requireContext(), "Unable to read selected file", Toast.LENGTH_SHORT).show()
                return@launch
            }
            activeImportEditText?.setText(content)
            Toast.makeText(requireContext(), "Loaded file into import box", Toast.LENGTH_SHORT).show()
        }
    }

    private val pickRestoreJsonLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri == null) return@registerForActivityResult
        viewLifecycleOwner.lifecycleScope.launch {
            val content = readTextFromUri(uri)
            if (content == null) {
                Toast.makeText(requireContext(), "Unable to read selected JSON file", Toast.LENGTH_SHORT).show()
                return@launch
            }
            activeRestoreEditText?.setText(content)
            Toast.makeText(requireContext(), "Loaded JSON backup into box", Toast.LENGTH_SHORT).show()
        }
    }

    private val createBackupJsonLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri: Uri? ->
        val json = pendingExportJsonContent
        pendingExportJsonContent = null
        if (uri == null || json == null) return@registerForActivityResult
        viewLifecycleOwner.lifecycleScope.launch {
            val ok = writeTextToUri(uri, json)
            val msg = if (ok) {
                "Saved JSON backup (${currentRounds.size} rounds)"
            } else {
                "Failed to save JSON backup file"
            }
            Toast.makeText(requireContext(), msg, Toast.LENGTH_SHORT).show()
        }
    }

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

        binding.switchHistoryLucky28Mode.setOnCheckedChangeListener { _, _ ->
            renderDisplayMode()
        }

        binding.switchCardViewMode.setOnCheckedChangeListener { _, _ ->
            renderDisplayMode()
        }

        binding.btnCopyAll.setOnClickListener {
            if (binding.switchHistoryLucky28Mode.isChecked) {
                if (currentLucky28Rounds.isEmpty()) {
                    Toast.makeText(requireContext(), "No Lucky 28 records to copy", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                val formatted = buildLucky28ExportText(currentLucky28Rounds, currentLucky28Brain)
                copyTextToClipboard("ChametAutoLogger Lucky 28 History", formatted)
                Toast.makeText(
                    requireContext(),
                    "Copied ${currentLucky28Rounds.size} Lucky 28 round(s) as text",
                    Toast.LENGTH_SHORT
                ).show()
                return@setOnClickListener
            }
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

        binding.btnImportData.setOnClickListener {
            showImportDataDialog()
        }

        binding.btnExportJson.setOnClickListener {
            showExportJsonDialog()
        }

        binding.btnRestoreJson.setOnClickListener {
            showRestoreJsonDialog()
        }

        binding.btnClearAll.setOnClickListener {
            if (binding.switchHistoryLucky28Mode.isChecked) {
                if (currentLucky28Rounds.isEmpty() && currentLucky28Brain.evaluatedCount == 0) {
                    Snackbar.make(
                        binding.root,
                        "Lucky 28 history and AI weights are already at defaults",
                        Snackbar.LENGTH_SHORT
                    ).show()
                    return@setOnClickListener
                }
                MaterialAlertDialogBuilder(requireContext())
                    .setTitle("Reset Lucky 28 Brain & Data?")
                    .setMessage(
                        "This will permanently delete all ${currentLucky28Rounds.size} logged Lucky 28 round(s) and reset the 6 learned Lucky 28 weights back to defaults (35/22/15/15/8/5) with 0 evaluated rounds."
                    )
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Reset Lucky 28") { _, _ ->
                        viewLifecycleOwner.lifecycleScope.launch {
                            withContext(Dispatchers.IO) {
                                app.repository.resetLucky28BrainAndData()
                            }
                            app.lucky28SessionTracker.resetRound()
                            Toast.makeText(
                                requireContext(),
                                "Lucky 28 brain and round logs reset",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                    .show()
                return@setOnClickListener
            }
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
                    "This will permanently delete all ${currentRounds.size} logged race record(s) and reset all 11 local AI models, Stacking Judge stats, and AdaptBot's 6 learned weights back to defaults (40/24/16/8/7/5) with 0 evaluated rounds."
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
        activeImportEditText = null
        activeRestoreEditText = null
        _binding = null
        super.onDestroyView()
    }

    private fun showImportDataDialog() {
        val dialogBinding = DialogImportDataBinding.inflate(layoutInflater)
        activeImportEditText = dialogBinding.editImportText

        dialogBinding.btnPickImportFile.setOnClickListener {
            pickImportFileLauncher.launch(arrayOf("text/*", "application/json", "*/*"))
        }
        dialogBinding.btnPasteClipboardImport.setOnClickListener {
            val clipText = readTextFromClipboard()
            if (clipText.isNullOrBlank()) {
                Toast.makeText(requireContext(), "Clipboard is empty", Toast.LENGTH_SHORT).show()
            } else {
                dialogBinding.editImportText.setText(clipText)
            }
        }

        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle("Import Historical Race Logs")
            .setView(dialogBinding.root)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Import") { _, _ ->
                val rawText = dialogBinding.editImportText.text?.toString().orEmpty()
                val trainAi = dialogBinding.switchTrainAiOnImport.isChecked
                executeTextOrJsonImport(rawText, trainAi)
            }
            .create()

        dialog.setOnDismissListener {
            if (activeImportEditText === dialogBinding.editImportText) {
                activeImportEditText = null
            }
        }
        dialog.show()
    }

    private fun executeTextOrJsonImport(rawText: String, trainAi: Boolean) {
        if (rawText.isBlank()) {
            Toast.makeText(requireContext(), "Paste race logs or pick a file first", Toast.LENGTH_SHORT).show()
            return
        }

        viewLifecycleOwner.lifecycleScope.launch {
            val prepared = withContext(Dispatchers.Default) {
                val existing = withContext(Dispatchers.IO) {
                    app.repository.getAllRoundsOnce()
                }
                val brain = withContext(Dispatchers.IO) {
                    app.repository.getAiBrainStateOnce()
                }
                val speedMatrix = withContext(Dispatchers.IO) {
                    app.repository.getSpeedMatrixOnce()
                }
                RaceLogImporter.prepareAndTrainImport(
                    rawText = rawText,
                    existingRounds = existing,
                    currentBrain = brain,
                    trainAi = trainAi,
                    aiEngine = app.aiScoringEngine,
                    speedMatrix = speedMatrix
                )
            }

            withContext(Dispatchers.IO) {
                if (prepared.roundsToInsert.isNotEmpty()) {
                    val brainToSave = if (prepared.trainedAi) {
                        prepared.updatedBrain
                    } else {
                        null
                    }
                    app.repository.importRounds(prepared.roundsToInsert, brainToSave)
                }
            }

            val summary = prepared.buildSummaryMessage()
            Snackbar.make(binding.root, summary, Snackbar.LENGTH_LONG).show()
        }
    }

    private fun showExportJsonDialog() {
        viewLifecycleOwner.lifecycleScope.launch {
            val json = withContext(Dispatchers.Default) {
                val rounds = withContext(Dispatchers.IO) {
                    app.repository.getAllRoundsOnce()
                }
                val brain = withContext(Dispatchers.IO) {
                    app.repository.getAiBrainStateOnce()
                }
                BackupJsonCodec.serializeBackup(rounds, brain)
            }

            val dateSlug = SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date())
            val defaultFileName = "ChametAutoLogger_Backup_$dateSlug.json"

            MaterialAlertDialogBuilder(requireContext())
                .setTitle("Export JSON Backup")
                .setMessage(
                    "Prepared full backup containing ${currentRounds.size} round(s) and current AI brain weights (${String.format(Locale.US, "%.1f%%", currentBrain.accuracyPercent)} accuracy).\n\nJSON size: ${json.length} chars"
                )
                .setNegativeButton("Close", null)
                .setNeutralButton("Copy JSON") { _, _ ->
                    copyTextToClipboard("ChametAutoLogger JSON Backup", json)
                    Toast.makeText(
                        requireContext(),
                        "Copied full JSON backup to clipboard",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                .setPositiveButton("Save .json File") { _, _ ->
                    pendingExportJsonContent = json
                    createBackupJsonLauncher.launch(defaultFileName)
                }
                .show()
        }
    }

    private fun showRestoreJsonDialog() {
        val dialogBinding = DialogRestoreJsonBinding.inflate(layoutInflater)
        activeRestoreEditText = dialogBinding.editRestoreJson

        dialogBinding.btnPickJsonBackup.setOnClickListener {
            pickRestoreJsonLauncher.launch(arrayOf("application/json", "text/*", "*/*"))
        }
        dialogBinding.btnPasteJsonBackup.setOnClickListener {
            val clipText = readTextFromClipboard()
            if (clipText.isNullOrBlank()) {
                Toast.makeText(requireContext(), "Clipboard is empty", Toast.LENGTH_SHORT).show()
            } else {
                dialogBinding.editRestoreJson.setText(clipText)
            }
        }

        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle("Restore JSON Backup")
            .setView(dialogBinding.root)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Restore") { _, _ ->
                val rawJson = dialogBinding.editRestoreJson.text?.toString().orEmpty()
                val replaceAll = dialogBinding.radioRestoreReplace.isChecked
                executeRestoreJsonBackup(rawJson, replaceAll)
            }
            .create()

        dialog.setOnDismissListener {
            if (activeRestoreEditText === dialogBinding.editRestoreJson) {
                activeRestoreEditText = null
            }
        }
        dialog.show()
    }

    private fun executeRestoreJsonBackup(rawJson: String, replaceAll: Boolean) {
        if (rawJson.isBlank()) {
            Toast.makeText(requireContext(), "Paste JSON backup or pick a file first", Toast.LENGTH_SHORT).show()
            return
        }

        viewLifecycleOwner.lifecycleScope.launch {
            val parseResult = withContext(Dispatchers.Default) {
                BackupJsonCodec.parseBackup(rawJson)
            }
            if (parseResult is BackupParseResult.Failure) {
                Snackbar.make(binding.root, parseResult.reason, Snackbar.LENGTH_LONG).show()
                return@launch
            }

            val payload = (parseResult as BackupParseResult.Success).payload
            if (replaceAll) {
                val restoredBrain = withContext(Dispatchers.Default) {
                    val baseBrain = payload.brainState ?: AiBrainState()
                    if (payload.rounds.isNotEmpty() && baseBrain.step3Calibration.evaluatedRounds == 0) {
                        val matrix = withContext(Dispatchers.IO) {
                            app.repository.getSpeedMatrixOnce()
                        }
                        val backTrainedStep3 = com.chamet.autologger.ai.SelfTrainer()
                            .backTrainFromHistory(
                                rounds = payload.rounds,
                                startingCalibration = baseBrain.step3Calibration,
                                speedMatrix = matrix
                            )
                        baseBrain.copy(step3Calibration = backTrainedStep3)
                    } else {
                        baseBrain
                    }
                }
                withContext(Dispatchers.IO) {
                    app.repository.replaceWithBackup(payload.rounds, restoredBrain)
                }
                app.sessionTracker.reset()
                Snackbar.make(
                    binding.root,
                    "Restored backup cleanly: ${payload.rounds.size} round(s) & AI weights loaded.",
                    Snackbar.LENGTH_LONG
                ).show()
            } else {
                val prepared = withContext(Dispatchers.Default) {
                    val existing = withContext(Dispatchers.IO) {
                        app.repository.getAllRoundsOnce()
                    }
                    val currentBrain = withContext(Dispatchers.IO) {
                        app.repository.getAiBrainStateOnce()
                    }
                    val speedMatrix = withContext(Dispatchers.IO) {
                        app.repository.getSpeedMatrixOnce()
                    }
                    // If current brain is untouched defaults and backup includes learned weights, inherit backup weights
                    val useBackupBrainDirectly = currentBrain.evaluatedCount == 0 &&
                        existing.isEmpty() &&
                        payload.brainState != null
                    val result = RaceLogImporter.prepareAndTrainImport(
                        rawText = rawJson,
                        existingRounds = existing,
                        currentBrain = currentBrain,
                        trainAi = !useBackupBrainDirectly,
                        aiEngine = app.aiScoringEngine,
                        speedMatrix = speedMatrix
                    )
                    if (useBackupBrainDirectly && payload.brainState != null) {
                        result.copy(updatedBrain = payload.brainState)
                    } else {
                        result
                    }
                }

                withContext(Dispatchers.IO) {
                    app.repository.importRounds(
                        rounds = prepared.roundsToInsert,
                        updatedBrain = prepared.updatedBrain
                    )
                }

                val accText = String.format(Locale.US, "%.1f%%", prepared.updatedBrain.accuracyPercent)
                Snackbar.make(
                    binding.root,
                    "Merged ${prepared.importedCount} round(s) (${prepared.duplicateCount} duplicates skipped). AI Accuracy: $accText",
                    Snackbar.LENGTH_LONG
                ).show()
            }
        }
    }

    private suspend fun readTextFromUri(uri: Uri): String? = withContext(Dispatchers.IO) {
        try {
            requireContext().contentResolver.openInputStream(uri)?.bufferedReader()?.use {
                it.readText()
            }
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun writeTextToUri(uri: Uri, content: String): Boolean = withContext(Dispatchers.IO) {
        try {
            requireContext().contentResolver.openOutputStream(uri)?.bufferedWriter()?.use {
                it.write(content)
            }
            true
        } catch (_: Throwable) {
            false
        }
    }

    private data class CombinedHistoryState(
        val raceRounds: List<RaceRound>,
        val raceBrain: AiBrainState,
        val lucky28Rounds: List<Lucky28Round>,
        val lucky28Brain: Lucky28BrainState
    )

    private fun observeHistoryAndBrain() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(
                    app.repository.observeAllRounds(),
                    app.repository.observeAiBrainState(),
                    app.repository.observeLucky28Rounds(),
                    app.repository.observeLucky28BrainState()
                ) { raceRounds, raceBrain, lucky28Rounds, lucky28Brain ->
                    CombinedHistoryState(raceRounds, raceBrain, lucky28Rounds, lucky28Brain)
                }.collect { state ->
                    currentRounds = state.raceRounds
                    currentBrain = state.raceBrain
                    currentLucky28Rounds = state.lucky28Rounds
                    currentLucky28Brain = state.lucky28Brain

                    adapter.submitList(state.raceRounds)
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

    private fun bindLucky28BrainWeightsGrid(brain: Lucky28BrainState) {
        binding.txtHistoryBrainSummary.text = String.format(
            Locale.US,
            "L28 Top8: %.1f%% (%d/%d) • Top1: %.1f%% • Clean: %d • Streak: %d",
            brain.top8AccuracyPercent,
            brain.top8HitCount,
            brain.evaluatedCount,
            brain.top1AccuracyPercent,
            brain.redAvoidedSuccessCount,
            brain.currentStreak
        )
        binding.txtWeightExact.text = String.format(Locale.US, "D %.1f%%", brain.dicePriorWeight)
        binding.txtWeightSlot.text = String.format(Locale.US, "B %.1f%%", brain.barSweetSpotWeight)
        binding.txtWeightTrack.text = String.format(Locale.US, "S %.1f%%", brain.sideEdgeWeight)
        binding.txtWeightH2h.text = String.format(Locale.US, "P %.1f%%", brain.parityEdgeWeight)
        binding.txtWeightForm.text = String.format(Locale.US, "Y %.1f%%", brain.lowYellowWeight)
        binding.txtWeightPos.text = String.format(Locale.US, "H %.1f%%", brain.historyNeighborWeight)
    }

    private fun renderDisplayMode() {
        val lucky28Mode = binding.switchHistoryLucky28Mode.isChecked
        if (lucky28Mode) {
            bindLucky28BrainWeightsGrid(currentLucky28Brain)
            binding.txtHistoryCount.text = if (currentLucky28Rounds.size == 1) {
                "1 Lucky 28 round logged"
            } else {
                "${currentLucky28Rounds.size} Lucky 28 rounds logged"
            }
            binding.btnCopyAll.isEnabled = currentLucky28Rounds.isNotEmpty()
            binding.btnExportJson.isEnabled = currentRounds.isNotEmpty() || currentBrain.evaluatedCount > 0
            binding.btnClearAll.isEnabled =
                currentLucky28Rounds.isNotEmpty() || currentLucky28Brain.evaluatedCount > 0
            binding.switchCardViewMode.visibility = View.GONE
            binding.txtPlainTextAll.text =
                buildLucky28ExportText(currentLucky28Rounds, currentLucky28Brain)

            if (currentLucky28Rounds.isEmpty()) {
                binding.emptyHistoryContainer.visibility = View.VISIBLE
                binding.recyclerHistory.visibility = View.GONE
                binding.scrollPlainText.visibility = View.GONE
            } else {
                binding.emptyHistoryContainer.visibility = View.GONE
                binding.recyclerHistory.visibility = View.GONE
                binding.scrollPlainText.visibility = View.VISIBLE
            }
        } else {
            bindBrainWeightsGrid(currentBrain)
            binding.txtHistoryCount.text = if (currentRounds.size == 1) {
                "1 round logged"
            } else {
                "${currentRounds.size} rounds logged"
            }
            binding.btnCopyAll.isEnabled = currentRounds.isNotEmpty()
            binding.btnExportJson.isEnabled = currentRounds.isNotEmpty() || currentBrain.evaluatedCount > 0
            binding.btnClearAll.isEnabled =
                currentRounds.isNotEmpty() || currentBrain.evaluatedCount > 0
            binding.switchCardViewMode.visibility = View.VISIBLE
            binding.txtPlainTextAll.text = buildExportText(currentRounds, currentBrain)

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
    }

    private fun copyTextToClipboard(label: String, text: String) {
        try {
            val clipboard =
                requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
        } catch (_: Throwable) {
        }
    }

    private fun readTextFromClipboard(): String? {
        return try {
            val clipboard =
                requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            val item = clipboard.primaryClip?.getItemAt(0) ?: return null
            item.coerceToText(requireContext())?.toString()
        } catch (_: Throwable) {
            null
        }
    }

    companion object {
        fun buildExportText(rounds: List<RaceRound>, brain: AiBrainState): String {
            val modelStatsMap = com.chamet.autologger.ai.council.CouncilConsensusEngine
                .computePerModelAccuracy(rounds, brain)
            val evaluatedModels = com.chamet.autologger.ai.council.CouncilConsensusEngine
                .COUNCIL_MODEL_ORDER
                .mapNotNull { modelStatsMap[it] }
                .filter { it.hasData }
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
                append(
                    String.format(
                        Locale.US,
                        "Speed Calibration: Speed %.1f%% | Odds %.1f%% | Momentum %.1f%% | High-Conf Hit %.1f%% | Skip %.1f%% | Hidden Acc %.1f%%\n",
                        brain.step3Calibration.normalizedSpeedWeight,
                        brain.step3Calibration.normalizedOddsWeight,
                        brain.step3Calibration.normalizedMomentumWeight,
                        brain.step3Calibration.highConfidenceHitRatePercent,
                        brain.step3Calibration.skipRatePercent,
                        brain.step3Calibration.hiddenTrackAccuracyPercent
                    )
                )
                if (evaluatedModels.isNotEmpty()) {
                    val aiLine = evaluatedModels.joinToString(" | ") { stat ->
                        String.format(
                            Locale.US,
                            "%s %.1f%% (%d/%d)",
                            stat.modelId.displayName,
                            stat.accuracyPercent,
                            stat.correctCount,
                            stat.evaluatedCount
                        )
                    }
                    append("11-AI Accuracy: $aiLine\n")
                }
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

        fun buildLucky28ExportText(
            rounds: List<Lucky28Round>,
            brain: Lucky28BrainState
        ): String {
            return buildString {
                append("=== ChametAutoLogger Lucky 28 (0-27) Export ===\n")
                append(
                    String.format(
                        Locale.US,
                        "Total Rounds: %d | Top-8 Hit: %.1f%% (%d/%d) | Top-1 Hit: %.1f%% (%d/%d) | Red-Safe Clean: %d | Streak: %d (Best %d)\n",
                        rounds.size,
                        brain.top8AccuracyPercent,
                        brain.top8HitCount,
                        brain.evaluatedCount,
                        brain.top1AccuracyPercent,
                        brain.top1HitCount,
                        brain.evaluatedCount,
                        brain.redAvoidedSuccessCount,
                        brain.currentStreak,
                        brain.bestStreak
                    )
                )
                append("Learned Weights: ${brain.toWeightsSummary()}\n")
                append("------------------------------------------------------------\n")
                val total = rounds.size
                rounds.forEachIndexed { index, round ->
                    val roundNum = total - index
                    append(round.toCopyableText(rowNumber = roundNum))
                    append("\n\n")
                }
            }.trimEnd()
        }
    }
}
