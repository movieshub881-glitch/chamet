package com.chamet.autologger.ui

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.chamet.autologger.ChametAutoLoggerApp
import com.chamet.autologger.R
import com.chamet.autologger.databinding.ActivityMainBinding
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

        if (savedInstanceState == null) {
            val startTab = intent?.getStringExtra(EXTRA_OPEN_TAB)
            when (startTab) {
                TAB_HISTORY -> binding.bottomNav.selectedItemId = R.id.nav_history
                TAB_INSIGHTS -> binding.bottomNav.selectedItemId = R.id.nav_insights
                TAB_AI_SETTINGS -> binding.bottomNav.selectedItemId = R.id.nav_ai_settings
                else -> binding.bottomNav.selectedItemId = R.id.nav_dashboard
            }
        }

        observeRoundCount()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        when (intent.getStringExtra(EXTRA_OPEN_TAB)) {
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

    companion object {
        const val EXTRA_OPEN_TAB = "extra_open_tab"
        const val TAB_DASHBOARD = "dashboard"
        const val TAB_HISTORY = "history"
        const val TAB_INSIGHTS = "insights"
        const val TAB_AI_SETTINGS = "ai_settings"

        private const val TAG_DASHBOARD = "tag_dashboard"
        private const val TAG_HISTORY = "tag_history"
        private const val TAG_INSIGHTS = "tag_insights"
        private const val TAG_AI_SETTINGS = "tag_ai_settings"
    }
}
