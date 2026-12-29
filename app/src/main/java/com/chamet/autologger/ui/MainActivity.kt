package com.chamet.autologger.ui

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.chamet.autologger.ChametAutoLoggerApp
import com.chamet.autologger.R
import com.chamet.autologger.ai.cloud.AiProvider
import com.chamet.autologger.databinding.ActivityMainBinding
import com.chamet.autologger.service.OverlayStateBus
import kotlinx.coroutines.launch

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private val app: ChametAutoLoggerApp by lazy { application as ChametAutoLoggerApp }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.bottomNav.setOnItemSelectedListener { item ->
            when (item.itemId) {
                R.id.nav_dashboard -> {
                    showFragment(DashboardFragment(), TAG_DASHBOARD)
                    true
                }
                R.id.nav_council -> {
                    showFragment(AiCouncilFragment(), TAG_COUNCIL)
                    true
                }
                R.id.nav_history -> {
                    showFragment(HistoryFragment(), TAG_HISTORY)
                    true
                }
                R.id.nav_insights -> {
                    showFragment(InsightsFragment(), TAG_INSIGHTS)
                    true
                }
                R.id.nav_ai_settings -> {
                    showFragment(AiSettingsFragment(), TAG_AI_SETTINGS)
                    true
                }
                else -> false
            }
        }

        binding.bannerActiveAiPill.setOnClickListener {
            binding.bottomNav.selectedItemId = R.id.nav_ai_settings
        }

        if (savedInstanceState == null) {
            val startTab = intent?.getStringExtra(EXTRA_OPEN_TAB)
            when (startTab) {
                TAB_COUNCIL -> binding.bottomNav.selectedItemId = R.id.nav_council
                TAB_HISTORY -> binding.bottomNav.selectedItemId = R.id.nav_history
                TAB_INSIGHTS -> binding.bottomNav.selectedItemId = R.id.nav_insights
                TAB_AI_SETTINGS -> binding.bottomNav.selectedItemId = R.id.nav_ai_settings
                else -> binding.bottomNav.selectedItemId = R.id.nav_dashboard
            }
        }

        observeRoundCount()
        observeActiveAiPill()
        refreshTopAiPillFromPrefs()
    }

    fun openTab(navItemId: Int) {
        binding.bottomNav.selectedItemId = navItemId
    }

    override fun onResume() {
        super.onResume()
        refreshTopAiPillFromPrefs()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        when (intent.getStringExtra(EXTRA_OPEN_TAB)) {
            TAB_COUNCIL -> binding.bottomNav.selectedItemId = R.id.nav_council
            TAB_HISTORY -> binding.bottomNav.selectedItemId = R.id.nav_history
            TAB_INSIGHTS -> binding.bottomNav.selectedItemId = R.id.nav_insights
            TAB_AI_SETTINGS -> binding.bottomNav.selectedItemId = R.id.nav_ai_settings
        }
    }

    private fun showFragment(fragment: Fragment, tag: String) {
        val existing = supportFragmentManager.findFragmentByTag(tag)
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragmentContainer, existing ?: fragment, tag)
            .commit()
    }

    private fun observeRoundCount() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.repository.observeRoundCount().collect { count ->
                    binding.txtHeaderCount.text = if (count == 1) "1 log" else "$count logs"
                }
            }
        }
    }

    private fun observeActiveAiPill() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                OverlayStateBus.state.collect { state ->
                    val council = state.councilSnapshot
                    if (council != null) {
                        val activeSeats = council.members
                            .filter { it.status == com.chamet.autologger.ai.council.CouncilMemberStatus.ACTIVE }
                            .joinToString("+") { it.provider.shortCode }
                        binding.txtMainActiveProviderPill.text =
                            "Council Live [$activeSeats] • ${council.consensus.consensusBadge}"
                        val colorRes = when (council.consensus.confidenceTier) {
                            "HIGH" -> R.color.accent_emerald
                            "MEDIUM" -> R.color.accent_amber
                            else -> R.color.accent_cyan
                        }
                        binding.txtMainActiveProviderPill.setTextColor(ContextCompat.getColor(this@MainActivity, colorRes))
                    } else if (state.isServiceRunning) {
                        renderTopAiPill(state.activeProviderBadge, state.activeModelId)
                    } else {
                        refreshTopAiPillFromPrefs()
                    }
                }
            }
        }
    }

    private fun refreshTopAiPillFromPrefs() {
        val prefs = app.preferences
        val primary = AiProvider.fromId(prefs.primaryAiProviderId)
        if (!prefs.hybridCloudAiEnabled || primary == AiProvider.LOCAL_AI || !prefs.hasAnyConfiguredCloudProvider()) {
            renderTopAiPill(AiProvider.LOCAL_AI.badgeName, "")
            return
        }
        val activeChain = app.multiProviderAiManager.resolveOrderedCloudChain(
            configs = app.multiProviderAiManager.buildConfigsFromPreferences(prefs),
            primaryProvider = primary
        )
        if (activeChain.size >= 2) {
            val codes = (listOf(AiProvider.LOCAL_AI) + activeChain.map { it.provider })
                .joinToString("+") { it.shortCode }
            binding.txtMainActiveProviderPill.text =
                "Council Ready: $codes (${activeChain.size + 1}/4 Parallel • Tap AI API)"
            binding.txtMainActiveProviderPill.setTextColor(ContextCompat.getColor(this, R.color.accent_emerald))
            return
        }
        val first = activeChain.firstOrNull()
        renderTopAiPill(
            providerName = first?.provider?.badgeName ?: AiProvider.LOCAL_AI.badgeName,
            modelId = first?.model.orEmpty()
        )
    }

    private fun renderTopAiPill(providerName: String, modelId: String) {
        val label = if (modelId.isNotBlank() && providerName != AiProvider.LOCAL_AI.badgeName) {
            "Council: Local + $providerName ($modelId)"
        } else {
            "AI: $providerName (Tap to add Cloud AIs)"
        }
        binding.txtMainActiveProviderPill.text = label
        val colorRes = when (providerName) {
            AiProvider.GEMINI.badgeName -> R.color.accent_cyan
            AiProvider.OPENROUTER.badgeName -> R.color.accent_emerald
            AiProvider.GROQ.badgeName -> R.color.accent_violet
            else -> R.color.accent_amber
        }
        binding.txtMainActiveProviderPill.setTextColor(ContextCompat.getColor(this, colorRes))
    }

    companion object {
        const val EXTRA_OPEN_TAB = "extra_open_tab"
        const val TAB_DASHBOARD = "dashboard"
        const val TAB_COUNCIL = "council"
        const val TAB_HISTORY = "history"
        const val TAB_INSIGHTS = "insights"
        const val TAB_AI_SETTINGS = "ai_settings"

        private const val TAG_DASHBOARD = "tag_dashboard"
        private const val TAG_COUNCIL = "tag_council"
        private const val TAG_HISTORY = "tag_history"
        private const val TAG_INSIGHTS = "tag_insights"
        private const val TAG_AI_SETTINGS = "tag_ai_settings"
    }
}
