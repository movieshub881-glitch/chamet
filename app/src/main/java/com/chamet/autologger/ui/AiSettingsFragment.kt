package com.chamet.autologger.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.chamet.autologger.ChametAutoLoggerApp
import com.chamet.autologger.R
import com.chamet.autologger.ai.cloud.AiProvider
import com.chamet.autologger.ai.cloud.CloudProviderConfig
import com.chamet.autologger.ai.council.CouncilConsensusEngine
import com.chamet.autologger.ai.council.ProviderAccuracyStat
import com.chamet.autologger.databinding.FragmentAiSettingsBinding
import com.chamet.autologger.service.OverlayStateBus
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class AiSettingsFragment : Fragment() {

    private var _binding: FragmentAiSettingsBinding? = null
    private val binding get() = _binding!!

    private val app: ChametAutoLoggerApp
        get() = requireActivity().application as ChametAutoLoggerApp

    private val selectableProviders = listOf(
        AiProvider.GEMINI,
        AiProvider.OPENROUTER,
        AiProvider.GROQ,
        AiProvider.LOCAL_AI
    )

    private var isLoadingUi = false
    private val lastAutoFetchedKeyByProvider = mutableMapOf<AiProvider, String>()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = FragmentAiSettingsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setupSpinner()
        loadSavedSettings()
        setupListeners()
        updateFallbackChainPreview()
        observePerAiAccuracy()
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    private fun setupSpinner() {
        val labels = selectableProviders.map { it.displayTitle }
        binding.spinnerPrimaryProvider.adapter = ArrayAdapter(
            requireContext(),
            android.R.layout.simple_spinner_dropdown_item,
            labels
        )
        binding.spinnerPrimaryProvider.onItemSelectedListener =
            object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(
                    parent: AdapterView<*>?,
                    view: View?,
                    position: Int,
                    id: Long
                ) {
                    updateFallbackChainPreview()
                }

                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
    }

    private fun loadSavedSettings() {
        isLoadingUi = true
        val prefs = app.preferences
        binding.switchHybridCloudEnabled.isChecked = prefs.hybridCloudAiEnabled

        val savedPrimary = AiProvider.fromId(prefs.primaryAiProviderId)
        val idx = selectableProviders.indexOf(savedPrimary).coerceAtLeast(0)
        binding.spinnerPrimaryProvider.setSelection(idx)

        binding.switchGeminiEnabled.isChecked = prefs.geminiEnabled
        binding.editGeminiKey.setText(prefs.geminiApiKey)
        binding.editGeminiModel.setText(prefs.geminiModel)

        binding.switchOpenRouterEnabled.isChecked = prefs.openRouterEnabled
        binding.editOpenRouterKey.setText(prefs.openRouterApiKey)
        binding.editOpenRouterModel.setText(prefs.openRouterModel)

        binding.switchGroqEnabled.isChecked = prefs.groqEnabled
        binding.editGroqKey.setText(prefs.groqApiKey)
        binding.editGroqModel.setText(prefs.groqModel)
        isLoadingUi = false
    }

    private fun setupListeners() {
        binding.switchHybridCloudEnabled.setOnCheckedChangeListener { _, _ ->
            updateFallbackChainPreview()
        }
        binding.switchGeminiEnabled.setOnCheckedChangeListener { _, _ ->
            updateFallbackChainPreview()
        }
        binding.switchOpenRouterEnabled.setOnCheckedChangeListener { _, _ ->
            updateFallbackChainPreview()
        }
        binding.switchGroqEnabled.setOnCheckedChangeListener { _, _ ->
            updateFallbackChainPreview()
        }

        attachKeyAutoFetchWatcher(AiProvider.GEMINI, binding.editGeminiKey)
        attachKeyAutoFetchWatcher(AiProvider.OPENROUTER, binding.editOpenRouterKey)
        attachKeyAutoFetchWatcher(AiProvider.GROQ, binding.editGroqKey)

        // Clipboard Paste / Copy shortcuts
        binding.btnPasteGeminiKey.setOnClickListener {
            pasteKeyAndAutoFetch(AiProvider.GEMINI, binding.editGeminiKey)
        }
        binding.btnCopyGeminiKey.setOnClickListener {
            copyMaskedOrKeyNotice(AiProvider.GEMINI, binding.editGeminiKey)
        }
        binding.btnPasteOpenRouterKey.setOnClickListener {
            pasteKeyAndAutoFetch(AiProvider.OPENROUTER, binding.editOpenRouterKey)
        }
        binding.btnCopyOpenRouterKey.setOnClickListener {
            copyMaskedOrKeyNotice(AiProvider.OPENROUTER, binding.editOpenRouterKey)
        }
        binding.btnPasteGroqKey.setOnClickListener {
            pasteKeyAndAutoFetch(AiProvider.GROQ, binding.editGroqKey)
        }
        binding.btnCopyGroqKey.setOnClickListener {
            copyMaskedOrKeyNotice(AiProvider.GROQ, binding.editGroqKey)
        }

        // Current Gemini quick-select chips
        binding.btnPresetGemini35Lite.setOnClickListener {
            binding.editGeminiModel.setText("gemini-3.5-flash-lite")
        }
        binding.btnPresetGemini36.setOnClickListener {
            binding.editGeminiModel.setText("gemini-3.6-flash")
        }
        binding.btnPresetGemini38.setOnClickListener {
            binding.editGeminiModel.setText("gemini-3.8-flash")
        }
        binding.btnPresetGeminiHelium.setOnClickListener {
            binding.editGeminiModel.setText("gemini-helium")
        }

        // OpenRouter :free Vision quick-select chips
        binding.btnPresetOrQwen.setOnClickListener {
            binding.editOpenRouterModel.setText("qwen/qwen2.5-vl-72b-instruct:free")
        }
        binding.btnPresetOrLlama.setOnClickListener {
            binding.editOpenRouterModel.setText("meta-llama/llama-3.2-11b-vision-instruct:free")
        }
        binding.btnPresetOrGemma.setOnClickListener {
            binding.editOpenRouterModel.setText("google/gemma-3-27b-it:free")
        }

        // Groq quick-select chips
        binding.btnPresetGroqScout.setOnClickListener {
            binding.editGroqModel.setText("meta-llama/llama-4-scout-17b-16e-instruct")
        }
        binding.btnPresetGroqMaverick.setOnClickListener {
            binding.editGroqModel.setText("meta-llama/llama-4-maverick-17b-128e-instruct")
        }

        // Live Fetch Available Models + Searchable Picker
        binding.btnFetchGeminiModels.setOnClickListener {
            fetchModelsForProvider(AiProvider.GEMINI, openPickerWhenDone = true)
        }
        binding.btnPickGeminiModel.setOnClickListener {
            openModelPickerSheet(AiProvider.GEMINI)
        }
        binding.btnFetchOpenRouterModels.setOnClickListener {
            fetchModelsForProvider(AiProvider.OPENROUTER, openPickerWhenDone = true)
        }
        binding.btnPickOpenRouterModel.setOnClickListener {
            openModelPickerSheet(AiProvider.OPENROUTER)
        }
        binding.btnFetchGroqModels.setOnClickListener {
            fetchModelsForProvider(AiProvider.GROQ, openPickerWhenDone = true)
        }
        binding.btnPickGroqModel.setOnClickListener {
            openModelPickerSheet(AiProvider.GROQ)
        }

        // Per-provider API test buttons (with 404/429 Auto-Heal)
        binding.btnTestGemini.setOnClickListener {
            runSingleProviderTest(AiProvider.GEMINI)
        }
        binding.btnTestOpenRouter.setOnClickListener {
            runSingleProviderTest(AiProvider.OPENROUTER)
        }
        binding.btnTestGroq.setOnClickListener {
            runSingleProviderTest(AiProvider.GROQ)
        }

        // Smart Test & Save CTA
        binding.btnSmartTestAndSave.setOnClickListener {
            executeSmartTestAndSave()
        }
    }

    private fun attachKeyAutoFetchWatcher(provider: AiProvider, editText: TextInputEditText) {
        var prevLen = 0
        editText.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {
                prevLen = s?.length ?: 0
            }

            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}

            override fun afterTextChanged(s: Editable?) {
                if (isLoadingUi) return
                updateFallbackChainPreview()
                val text = s?.toString()?.trim().orEmpty()
                val looksLikePaste = (text.length - prevLen) >= 12
                if (looksLikePaste && looksLikeValidApiKey(provider, text) &&
                    lastAutoFetchedKeyByProvider[provider] != text
                ) {
                    lastAutoFetchedKeyByProvider[provider] = text
                    fetchModelsForProvider(provider, openPickerWhenDone = false)
                }
            }
        })
    }

    private fun looksLikeValidApiKey(provider: AiProvider, key: String): Boolean {
        if (key.length < 16) return false
        return when (provider) {
            AiProvider.GEMINI -> key.startsWith("AIza") || key.length >= 24
            AiProvider.OPENROUTER -> key.startsWith("sk-or-") || key.length >= 24
            AiProvider.GROQ -> key.startsWith("gsk_") || key.length >= 24
            AiProvider.LOCAL_AI -> false
        }
    }

    private fun pasteKeyAndAutoFetch(provider: AiProvider, targetEdit: TextInputEditText) {
        val clip = readClipboardText()
        if (clip.isNullOrBlank()) {
            Toast.makeText(requireContext(), "Clipboard is empty", Toast.LENGTH_SHORT).show()
            return
        }
        val cleanKey = clip.trim()
        isLoadingUi = true
        targetEdit.setText(cleanKey)
        targetEdit.setSelection(cleanKey.length)
        isLoadingUi = false
        updateFallbackChainPreview()
        persistAllPreferences()

        if (looksLikeValidApiKey(provider, cleanKey)) {
            lastAutoFetchedKeyByProvider[provider] = cleanKey
            fetchModelsForProvider(provider, openPickerWhenDone = false)
        }
    }

    private fun copyMaskedOrKeyNotice(provider: AiProvider, sourceEdit: TextInputEditText) {
        val value = sourceEdit.text?.toString()?.trim().orEmpty()
        if (value.isEmpty()) {
            Toast.makeText(requireContext(), "${provider.badgeName} key is empty", Toast.LENGTH_SHORT).show()
            return
        }
        try {
            val cm = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            cm.setPrimaryClip(ClipData.newPlainText("${provider.badgeName} API Key", value))
            Toast.makeText(requireContext(), "Copied ${provider.badgeName} key", Toast.LENGTH_SHORT).show()
        } catch (_: Throwable) {
        }
    }

    private fun fetchModelsForProvider(provider: AiProvider, openPickerWhenDone: Boolean) {
        val key = keyEditFor(provider).text?.toString()?.trim().orEmpty()
        val statusView = statusViewFor(provider)
        val ctx = context ?: return
        statusView.text = "Fetching live ${provider.badgeName} models..."
        statusView.setTextColor(ContextCompat.getColor(ctx, R.color.accent_cyan))

        viewLifecycleOwner.lifecycleScope.launch {
            val res = app.multiProviderAiManager.fetchAvailableModels(
                provider = provider,
                apiKey = key,
                useCache = false
            )
            val safeCtx = context ?: return@launch
            statusView.text = res.message
            statusView.setTextColor(
                ContextCompat.getColor(
                    safeCtx,
                    if (res.success) R.color.accent_emerald else R.color.accent_amber
                )
            )
            if (openPickerWhenDone && res.models.isNotEmpty()) {
                openModelPickerSheetWithList(provider, res.models)
            }
        }
    }

    private fun openModelPickerSheet(provider: AiProvider) {
        val cached = app.multiProviderAiManager.modelFetcher.getCachedModels(provider)
        if (cached.isNotEmpty()) {
            openModelPickerSheetWithList(provider, cached)
            return
        }
        val key = keyEditFor(provider).text?.toString()?.trim().orEmpty()
        if (provider == AiProvider.OPENROUTER || looksLikeValidApiKey(provider, key)) {
            val recommendedNow = app.multiProviderAiManager.modelFetcher.getRecommendedFallbackModels(provider)
            openModelPickerSheetWithList(provider, recommendedNow, autoRefreshOnOpen = true)
        } else {
            val defaults = app.multiProviderAiManager.modelFetcher.getRecommendedFallbackModels(provider)
            openModelPickerSheetWithList(provider, defaults)
        }
    }

    private fun openModelPickerSheetWithList(
        provider: AiProvider,
        models: List<com.chamet.autologger.ai.cloud.FetchedAiModel>,
        autoRefreshOnOpen: Boolean = false
    ) {
        val ctx = context ?: return
        val modelEdit = modelEditFor(provider)
        val currentId = modelEdit.text?.toString().orEmpty()

        val sheet = ModelPickerBottomSheet(
            context = ctx,
            provider = provider,
            allModels = models,
            currentSelectedId = currentId,
            onRefreshRequested = { onUpdated ->
                val freshKey = keyEditFor(provider).text?.toString()?.trim().orEmpty()
                viewLifecycleOwner.lifecycleScope.launch {
                    val fetched = app.multiProviderAiManager.fetchAvailableModels(
                        provider = provider,
                        apiKey = freshKey,
                        useCache = false
                    )
                    if (context != null) {
                        statusViewFor(provider).text = fetched.message
                        statusViewFor(provider).setTextColor(
                            ContextCompat.getColor(
                                requireContext(),
                                if (fetched.success) R.color.accent_emerald else R.color.accent_amber
                            )
                        )
                    }
                    onUpdated(fetched.models, fetched.message)
                }
            },
            onModelPicked = { picked ->
                modelEdit.setText(picked.id)
                persistAllPreferences()
                syncTopAndOverlayBadges()
                Toast.makeText(ctx, "Selected ${picked.id}", Toast.LENGTH_SHORT).show()
            }
        )
        sheet.show()

        if (autoRefreshOnOpen) {
            fetchModelsForProvider(provider, openPickerWhenDone = false)
        }
    }

    private fun runSingleProviderTest(provider: AiProvider) {
        persistAllPreferences()
        val key = keyEditFor(provider).text?.toString().orEmpty()
        val model = modelEditFor(provider).text?.toString().orEmpty()
        val statusView = statusViewFor(provider)
        val ctx = context ?: return
        statusView.text = "Testing ${provider.badgeName} ($model)..."
        statusView.setTextColor(ContextCompat.getColor(ctx, R.color.accent_amber))

        viewLifecycleOwner.lifecycleScope.launch {
            val result = app.multiProviderAiManager.testProviderConnection(
                provider = provider,
                apiKey = key,
                model = model
            )
            val safeCtx = context ?: return@launch
            if (result.success && result.finalModel.isNotBlank() &&
                result.finalModel != modelEditFor(provider).text?.toString()?.trim()
            ) {
                modelEditFor(provider).setText(result.finalModel)
                app.preferences.updateModelForProvider(provider, result.finalModel)
            }
            statusView.text = result.message
            statusView.setTextColor(
                ContextCompat.getColor(
                    safeCtx,
                    if (result.success) R.color.accent_emerald else R.color.accent_rose
                )
            )
            syncTopAndOverlayBadges()
        }
    }

    private fun executeSmartTestAndSave() {
        persistAllPreferences()
        val prefs = app.preferences
        val primary = selectableProviders
            .getOrElse(binding.spinnerPrimaryProvider.selectedItemPosition) { AiProvider.GEMINI }

        if (!prefs.hybridCloudAiEnabled || primary == AiProvider.LOCAL_AI) {
            syncTopAndOverlayBadges()
            binding.txtSmartSaveSummary.text = "Saved • Offline On-Device Local AI mode active."
            binding.txtSmartSaveSummary.setTextColor(ContextCompat.getColor(requireContext(), R.color.accent_amber))
            Snackbar.make(binding.root, "Saved Local AI settings", Snackbar.LENGTH_SHORT).show()
            return
        }

        val chain = app.multiProviderAiManager.resolveOrderedCloudChain(
            configs = app.multiProviderAiManager.buildConfigsFromPreferences(prefs),
            primaryProvider = primary
        )
        if (chain.isEmpty()) {
            syncTopAndOverlayBadges()
            binding.txtSmartSaveSummary.text = "Saved • Add at least one API key to test Cloud Vision."
            binding.txtSmartSaveSummary.setTextColor(ContextCompat.getColor(requireContext(), R.color.accent_amber))
            Snackbar.make(binding.root, "Settings saved (Local AI active until an API key is added)", Snackbar.LENGTH_LONG).show()
            return
        }

        binding.btnSmartTestAndSave.isEnabled = false
        binding.txtSmartSaveSummary.text = "Smart testing ${chain.first().provider.badgeName} & saving..."
        binding.txtSmartSaveSummary.setTextColor(ContextCompat.getColor(requireContext(), R.color.accent_cyan))

        viewLifecycleOwner.lifecycleScope.launch {
            var connectedSummary: String? = null
            var lastFailure: String? = null

            for (cfg in chain) {
                val statusView = statusViewFor(cfg.provider)
                if (context != null) {
                    statusView.text = "Testing ${cfg.model}..."
                    statusView.setTextColor(ContextCompat.getColor(requireContext(), R.color.accent_amber))
                }

                // Auto-fetch live models when not yet cached so model picker is pre-populated
                if (app.multiProviderAiManager.modelFetcher.getCachedModels(cfg.provider).isEmpty()) {
                    app.multiProviderAiManager.fetchAvailableModels(cfg.provider, cfg.apiKey, useCache = false)
                }

                val testRes = app.multiProviderAiManager.testProviderConnection(
                    provider = cfg.provider,
                    apiKey = cfg.apiKey,
                    model = cfg.model
                )

                if (testRes.success && testRes.finalModel.isNotBlank()) {
                    modelEditFor(cfg.provider).setText(testRes.finalModel)
                    app.preferences.updateModelForProvider(cfg.provider, testRes.finalModel)
                }

                if (context != null) {
                    statusView.text = testRes.message
                    statusView.setTextColor(
                        ContextCompat.getColor(
                            requireContext(),
                            if (testRes.success) R.color.accent_emerald else R.color.accent_rose
                        )
                    )
                }

                if (testRes.success) {
                    connectedSummary = "${cfg.provider.badgeName} • ${testRes.message}"
                    break
                } else {
                    lastFailure = "${cfg.provider.badgeName}: ${testRes.message}"
                }
            }

            persistAllPreferences()
            syncTopAndOverlayBadges()

            val safeCtx = context ?: return@launch
            binding.btnSmartTestAndSave.isEnabled = true
            if (connectedSummary != null) {
                binding.txtSmartSaveSummary.text = connectedSummary
                binding.txtSmartSaveSummary.setTextColor(ContextCompat.getColor(safeCtx, R.color.accent_emerald))
                Snackbar.make(binding.root, connectedSummary, Snackbar.LENGTH_LONG).show()
            } else {
                val msg = "Saved keys • Cloud test failed ($lastFailure). Using Local AI fallback."
                binding.txtSmartSaveSummary.text = msg
                binding.txtSmartSaveSummary.setTextColor(ContextCompat.getColor(safeCtx, R.color.accent_rose))
                Snackbar.make(binding.root, msg, Snackbar.LENGTH_LONG).show()
            }
        }
    }

    private fun persistAllPreferences() {
        val prefs = app.preferences
        val selectedPrimary = selectableProviders
            .getOrElse(binding.spinnerPrimaryProvider.selectedItemPosition) { AiProvider.GEMINI }

        prefs.hybridCloudAiEnabled = binding.switchHybridCloudEnabled.isChecked
        prefs.primaryAiProviderId = selectedPrimary.id

        prefs.geminiEnabled = binding.switchGeminiEnabled.isChecked
        prefs.geminiApiKey = binding.editGeminiKey.text?.toString().orEmpty()
        prefs.geminiModel = binding.editGeminiModel.text?.toString().orEmpty()

        prefs.openRouterEnabled = binding.switchOpenRouterEnabled.isChecked
        prefs.openRouterApiKey = binding.editOpenRouterKey.text?.toString().orEmpty()
        prefs.openRouterModel = binding.editOpenRouterModel.text?.toString().orEmpty()

        prefs.groqEnabled = binding.switchGroqEnabled.isChecked
        prefs.groqApiKey = binding.editGroqKey.text?.toString().orEmpty()
        prefs.groqModel = binding.editGroqModel.text?.toString().orEmpty()

        app.multiProviderAiManager.clearCooldowns()
        updateFallbackChainPreview()
    }

    private fun observePerAiAccuracy() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                combine(
                    app.repository.observeAllRounds(),
                    app.repository.observeAiBrainState()
                ) { rounds, brain ->
                    withContext(Dispatchers.Default) {
                        CouncilConsensusEngine.computePerAiAccuracy(rounds, brain)
                    }
                }.collect { stats ->
                    bindProviderAccuracyStats(stats)
                }
            }
        }
    }

    private fun bindProviderAccuracyStats(stats: Map<AiProvider, ProviderAccuracyStat>) {
        val ctx = context ?: return
        fun formatChip(stat: ProviderAccuracyStat?): String = if (stat != null && stat.hasData) {
            String.format(
                Locale.US,
                "%s %.1f%% (%d/%d)",
                stat.provider.shortLabel,
                stat.accuracyPercent,
                stat.correctCount,
                stat.evaluatedCount
            )
        } else {
            "${stat?.provider?.shortLabel ?: ""} --"
        }

        binding.txtCouncilAccuracySummary.text = "Live Accuracy: " + listOf(
            AiProvider.LOCAL_AI,
            AiProvider.GEMINI,
            AiProvider.OPENROUTER,
            AiProvider.GROQ
        ).joinToString(" | ") { formatChip(stats[it]) }

        fun bindCardAcc(view: TextView, provider: AiProvider) {
            val s = stats[provider]
            if (s != null && s.hasData) {
                view.text = String.format(
                    Locale.US,
                    "Chamet Race Accuracy: %.1f%% (%d/%d HITs) • Streak: %d",
                    s.accuracyPercent,
                    s.correctCount,
                    s.evaluatedCount,
                    s.currentStreak
                )
                val color = when {
                    s.accuracyPercent >= 55.0 -> R.color.accent_emerald
                    s.accuracyPercent >= 35.0 -> R.color.accent_amber
                    else -> R.color.accent_rose
                }
                view.setTextColor(ContextCompat.getColor(ctx, color))
            } else {
                view.text = "Chamet Race Accuracy: -- (0 evaluated rounds)"
                view.setTextColor(ContextCompat.getColor(ctx, R.color.text_muted))
            }
        }

        bindCardAcc(binding.txtGeminiAccuracy, AiProvider.GEMINI)
        bindCardAcc(binding.txtOpenRouterAccuracy, AiProvider.OPENROUTER)
        bindCardAcc(binding.txtGroqAccuracy, AiProvider.GROQ)
    }

    private fun syncTopAndOverlayBadges() {
        val prefs = app.preferences
        val primary = AiProvider.fromId(prefs.primaryAiProviderId)
        if (!prefs.hybridCloudAiEnabled || primary == AiProvider.LOCAL_AI || !prefs.hasAnyConfiguredCloudProvider()) {
            OverlayStateBus.update {
                it.copy(
                    activeProviderBadge = AiProvider.LOCAL_AI.badgeName,
                    activeModelId = ""
                )
            }
            return
        }
        val activeChain = app.multiProviderAiManager.resolveOrderedCloudChain(
            configs = app.multiProviderAiManager.buildConfigsFromPreferences(prefs),
            primaryProvider = primary
        )
        val first = activeChain.firstOrNull()
        val badge = if (activeChain.size >= 2) {
            "Council (${activeChain.size + 1}/4)"
        } else {
            first?.provider?.badgeName ?: AiProvider.LOCAL_AI.badgeName
        }
        OverlayStateBus.update {
            it.copy(
                activeProviderBadge = badge,
                activeModelId = first?.model.orEmpty()
            )
        }
    }

    private fun updateFallbackChainPreview() {
        val enabled = binding.switchHybridCloudEnabled.isChecked
        val selectedPrimary = selectableProviders
            .getOrElse(binding.spinnerPrimaryProvider.selectedItemPosition) { AiProvider.GEMINI }

        if (!enabled || selectedPrimary == AiProvider.LOCAL_AI) {
            binding.txtFallbackChainPreview.text = "Council Seats: Local AI (On-Device Only)"
            return
        }

        val currentConfigs = listOf(
            CloudProviderConfig(
                AiProvider.GEMINI,
                binding.switchGeminiEnabled.isChecked,
                binding.editGeminiKey.text?.toString().orEmpty(),
                binding.editGeminiModel.text?.toString().orEmpty()
            ),
            CloudProviderConfig(
                AiProvider.OPENROUTER,
                binding.switchOpenRouterEnabled.isChecked,
                binding.editOpenRouterKey.text?.toString().orEmpty(),
                binding.editOpenRouterModel.text?.toString().orEmpty()
            ),
            CloudProviderConfig(
                AiProvider.GROQ,
                binding.switchGroqEnabled.isChecked,
                binding.editGroqKey.text?.toString().orEmpty(),
                binding.editGroqModel.text?.toString().orEmpty()
            )
        )
        val cloudChain = app.multiProviderAiManager.resolveOrderedCloudChain(
            configs = currentConfigs,
            primaryProvider = selectedPrimary
        )
        val labels = listOf(AiProvider.LOCAL_AI.badgeName) +
            cloudChain.map { "${it.provider.badgeName} (${it.model.ifBlank { it.provider.defaultModel }})" }
        binding.txtFallbackChainPreview.text =
            "Parallel Council (${labels.size}/4 Active): ${labels.joinToString(" + ")}"
    }

    private fun keyEditFor(provider: AiProvider): TextInputEditText = when (provider) {
        AiProvider.GEMINI -> binding.editGeminiKey
        AiProvider.OPENROUTER -> binding.editOpenRouterKey
        AiProvider.GROQ -> binding.editGroqKey
        AiProvider.LOCAL_AI -> binding.editGeminiKey
    }

    private fun modelEditFor(provider: AiProvider): TextInputEditText = when (provider) {
        AiProvider.GEMINI -> binding.editGeminiModel
        AiProvider.OPENROUTER -> binding.editOpenRouterModel
        AiProvider.GROQ -> binding.editGroqModel
        AiProvider.LOCAL_AI -> binding.editGeminiModel
    }

    private fun statusViewFor(provider: AiProvider): TextView = when (provider) {
        AiProvider.GEMINI -> binding.txtTestGeminiStatus
        AiProvider.OPENROUTER -> binding.txtTestOpenRouterStatus
        AiProvider.GROQ -> binding.txtTestGroqStatus
        AiProvider.LOCAL_AI -> binding.txtTestGeminiStatus
    }

    private fun readClipboardText(): String? {
        return try {
            val clipboard =
                requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.primaryClip?.getItemAt(0)?.coerceToText(requireContext())?.toString()
        } catch (_: Throwable) {
            null
        }
    }
}
