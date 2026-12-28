package com.chamet.autologger.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import com.chamet.autologger.ChametAutoLoggerApp
import com.chamet.autologger.R
import com.chamet.autologger.ai.cloud.AiProvider
import com.chamet.autologger.ai.cloud.CloudProviderConfig
import com.chamet.autologger.databinding.FragmentAiSettingsBinding
import com.chamet.autologger.service.OverlayStateBus
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.launch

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

        val keyWatcher = object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                updateFallbackChainPreview()
            }
        }
        binding.editGeminiKey.addTextChangedListener(keyWatcher)
        binding.editOpenRouterKey.addTextChangedListener(keyWatcher)
        binding.editGroqKey.addTextChangedListener(keyWatcher)

        // Quick preset buttons for convenient mobile model entry
        binding.btnPresetGemini25.setOnClickListener {
            binding.editGeminiModel.setText("gemini-2.5-flash")
        }
        binding.btnPresetGemini20.setOnClickListener {
            binding.editGeminiModel.setText("gemini-2.0-flash")
        }
        binding.btnPresetGeminiLite.setOnClickListener {
            binding.editGeminiModel.setText("gemini-2.5-flash-lite")
        }

        binding.btnPresetOrQwen.setOnClickListener {
            binding.editOpenRouterModel.setText("qwen/qwen2.5-vl-72b-instruct:free")
        }
        binding.btnPresetOrLlama.setOnClickListener {
            binding.editOpenRouterModel.setText("meta-llama/llama-3.2-11b-vision-instruct:free")
        }
        binding.btnPresetOrGemma.setOnClickListener {
            binding.editOpenRouterModel.setText("google/gemma-3-27b-it:free")
        }

        binding.btnPresetGroqScout.setOnClickListener {
            binding.editGroqModel.setText("meta-llama/llama-4-scout-17b-16e-instruct")
        }
        binding.btnPresetGroqMaverick.setOnClickListener {
            binding.editGroqModel.setText("meta-llama/llama-4-maverick-17b-128e-instruct")
        }

        binding.btnTestGemini.setOnClickListener {
            runProviderTest(
                provider = AiProvider.GEMINI,
                apiKey = binding.editGeminiKey.text?.toString().orEmpty(),
                model = binding.editGeminiModel.text?.toString().orEmpty(),
                statusView = binding.txtTestGeminiStatus
            )
        }
        binding.btnTestOpenRouter.setOnClickListener {
            runProviderTest(
                provider = AiProvider.OPENROUTER,
                apiKey = binding.editOpenRouterKey.text?.toString().orEmpty(),
                model = binding.editOpenRouterModel.text?.toString().orEmpty(),
                statusView = binding.txtTestOpenRouterStatus
            )
        }
        binding.btnTestGroq.setOnClickListener {
            runProviderTest(
                provider = AiProvider.GROQ,
                apiKey = binding.editGroqKey.text?.toString().orEmpty(),
                model = binding.editGroqModel.text?.toString().orEmpty(),
                statusView = binding.txtTestGroqStatus
            )
        }

        binding.btnSaveAiSettings.setOnClickListener {
            saveAllSettings(showConfirmation = true)
        }
    }

    private fun saveAllSettings(showConfirmation: Boolean) {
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

        if (!prefs.hybridCloudAiEnabled || selectedPrimary == AiProvider.LOCAL_AI || !prefs.hasAnyConfiguredCloudProvider()) {
            OverlayStateBus.update { it.copy(activeProviderBadge = AiProvider.LOCAL_AI.badgeName) }
        } else {
            val activeChain = app.multiProviderAiManager.resolveOrderedCloudChain(
                configs = app.multiProviderAiManager.buildConfigsFromPreferences(prefs),
                primaryProvider = selectedPrimary
            )
            val firstBadge = activeChain.firstOrNull()?.provider?.badgeName ?: AiProvider.LOCAL_AI.badgeName
            OverlayStateBus.update { it.copy(activeProviderBadge = firstBadge) }
        }

        if (showConfirmation) {
            Snackbar.make(
                binding.root,
                "AI settings & encrypted API keys saved",
                Snackbar.LENGTH_SHORT
            ).show()
        }
    }

    private fun updateFallbackChainPreview() {
        val enabled = binding.switchHybridCloudEnabled.isChecked
        val selectedPrimary = selectableProviders
            .getOrElse(binding.spinnerPrimaryProvider.selectedItemPosition) { AiProvider.GEMINI }

        if (!enabled || selectedPrimary == AiProvider.LOCAL_AI) {
            binding.txtFallbackChainPreview.text = "Active Chain: Local AI (On-Device Only)"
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
        val labels = cloudChain.map { it.provider.badgeName } + AiProvider.LOCAL_AI.badgeName
        binding.txtFallbackChainPreview.text = "Active Chain: ${labels.joinToString(" -> ")}"
    }

    private fun runProviderTest(
        provider: AiProvider,
        apiKey: String,
        model: String,
        statusView: TextView
    ) {
        saveAllSettings(showConfirmation = false)
        val ctx = context ?: return
        statusView.text = "Testing ${provider.badgeName}..."
        statusView.setTextColor(ContextCompat.getColor(ctx, R.color.accent_amber))

        viewLifecycleOwner.lifecycleScope.launch {
            val result = app.multiProviderAiManager.testProviderConnection(
                provider = provider,
                apiKey = apiKey,
                model = model
            )
            val safeCtx = context ?: return@launch
            statusView.text = result.message
            statusView.setTextColor(
                ContextCompat.getColor(
                    safeCtx,
                    if (result.success) R.color.accent_emerald else R.color.accent_rose
                )
            )
        }
    }
}
