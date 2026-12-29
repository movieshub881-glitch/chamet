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
                else -> false
            }
        }

        binding.bannerActiveAiPill.setOnClickListener {
            binding.bottomNav.selectedItemId = R.id.nav_council
        }

        if (savedInstanceState == null) {
            val startTab = intent?.getStringExtra(EXTRA_OPEN_TAB)
            when (startTab) {
                TAB_COUNCIL -> binding.bottomNav.selectedItemId = R.id.nav_council
                TAB_HISTORY -> binding.bottomNav.selectedItemId = R.id.nav_history
                TAB_INSIGHTS -> binding.bottomNav.selectedItemId = R.id.nav_insights
                else -> binding.bottomNav.selectedItemId = R.id.nav_dashboard
            }
        }

        observeRoundCount()
        observeActiveAiPill()
        refreshTopAiPillIdle()
    }

    fun openTab(navItemId: Int) {
        binding.bottomNav.selectedItemId = navItemId
    }

    override fun onResume() {
        super.onResume()
        refreshTopAiPillIdle()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        when (intent.getStringExtra(EXTRA_OPEN_TAB)) {
            TAB_COUNCIL -> binding.bottomNav.selectedItemId = R.id.nav_council
            TAB_HISTORY -> binding.bottomNav.selectedItemId = R.id.nav_history
            TAB_INSIGHTS -> binding.bottomNav.selectedItemId = R.id.nav_insights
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
                    val calPred = state.calibratedPrediction
                    val council = state.councilSnapshot
                    if (calPred != null) {
                        val pickTag = calPred.recommendedPick?.name ?: "SKIP"
                        binding.txtMainActiveProviderPill.text =
                            "Speed Engine • $pickTag • ${calPred.shortStatusPill}"
                        val colorRes = when (calPred.signal) {
                            com.chamet.autologger.ai.SpeedSignal.HIGH_CONFIDENCE -> R.color.accent_emerald
                            com.chamet.autologger.ai.SpeedSignal.UPSET_ALERT -> R.color.accent_amber
                            com.chamet.autologger.ai.SpeedSignal.SKIP -> R.color.accent_rose
                        }
                        binding.txtMainActiveProviderPill.setTextColor(
                            ContextCompat.getColor(this@MainActivity, colorRes)
                        )
                    } else if (council != null) {
                        binding.txtMainActiveProviderPill.text =
                            "11-AI Judge • ${council.consensus.consensusBadge} (${council.totalElapsedMs}ms)"
                        val colorRes = when (council.consensus.confidenceTier) {
                            "HIGH" -> R.color.accent_emerald
                            "MEDIUM" -> R.color.accent_amber
                            else -> R.color.accent_cyan
                        }
                        binding.txtMainActiveProviderPill.setTextColor(
                            ContextCompat.getColor(this@MainActivity, colorRes)
                        )
                    } else if (state.isServiceRunning) {
                        binding.txtMainActiveProviderPill.text =
                            "11-AI Council & Speed Engine Active"
                        binding.txtMainActiveProviderPill.setTextColor(
                            ContextCompat.getColor(this@MainActivity, R.color.accent_emerald)
                        )
                    } else {
                        refreshTopAiPillIdle()
                    }
                }
            }
        }
    }

    private fun refreshTopAiPillIdle() {
        binding.txtMainActiveProviderPill.text =
            "11-AI Council + Stacking Judge • 100% Offline"
        binding.txtMainActiveProviderPill.setTextColor(
            ContextCompat.getColor(this, R.color.accent_cyan)
        )
    }

    companion object {
        const val EXTRA_OPEN_TAB = "extra_open_tab"
        const val TAB_DASHBOARD = "dashboard"
        const val TAB_COUNCIL = "council"
        const val TAB_HISTORY = "history"
        const val TAB_INSIGHTS = "insights"

        private const val TAG_DASHBOARD = "tag_dashboard"
        private const val TAG_COUNCIL = "tag_council"
        private const val TAG_HISTORY = "tag_history"
        private const val TAG_INSIGHTS = "tag_insights"
    }
}
