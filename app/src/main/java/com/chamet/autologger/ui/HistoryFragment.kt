package com.chamet.autologger.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import com.chamet.autologger.ChametAutoLoggerApp
import com.chamet.autologger.databinding.FragmentHistoryBinding
import com.chamet.autologger.domain.model.RaceRound
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class HistoryFragment : Fragment() {

    private var _binding: FragmentHistoryBinding? = null
    private val binding get() = _binding!!

    private val app: ChametAutoLoggerApp
        get() = requireActivity().application as ChametAutoLoggerApp

    private var currentRounds: List<RaceRound> = emptyList()
    private lateinit var adapter: HistoryAdapter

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
            Snackbar.make(binding.root, "Copied round record", Snackbar.LENGTH_SHORT).show()
        }

        binding.recyclerHistory.layoutManager = LinearLayoutManager(requireContext())
        binding.recyclerHistory.adapter = adapter

        binding.switchPlainTextMode.setOnCheckedChangeListener { _, _ ->
            renderDisplayMode()
        }

        binding.btnCopyAll.setOnClickListener {
            if (currentRounds.isEmpty()) {
                Snackbar.make(binding.root, "No records to copy", Snackbar.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val formatted = buildCopyAllText(currentRounds)
            copyTextToClipboard("ChametAutoLogger History", formatted)
            Snackbar.make(
                binding.root,
                "Copied ${currentRounds.size} record(s) to clipboard",
                Snackbar.LENGTH_SHORT
            ).show()
        }

        binding.btnClearAll.setOnClickListener {
            if (currentRounds.isEmpty()) {
                Snackbar.make(binding.root, "History is already empty", Snackbar.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            MaterialAlertDialogBuilder(requireContext())
                .setTitle("Clear All Logs?")
                .setMessage("This will permanently delete all ${currentRounds.size} logged race record(s).")
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Clear All") { _, _ ->
                    viewLifecycleOwner.lifecycleScope.launch {
                        withContext(Dispatchers.IO) {
                            app.repository.clearAllRounds()
                        }
                        app.sessionTracker.reset()
                        Snackbar.make(binding.root, "All logs cleared", Snackbar.LENGTH_SHORT).show()
                    }
                }
                .show()
        }

        observeHistory()
    }

    override fun onDestroyView() {
        _binding = null
        super.onDestroyView()
    }

    private fun observeHistory() {
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.repository.observeAllRounds().collect { rounds ->
                    currentRounds = rounds
                    binding.txtHistoryCount.text = if (rounds.size == 1) {
                        "1 round logged"
                    } else {
                        "${rounds.size} rounds logged"
                    }
                    binding.btnCopyAll.isEnabled = rounds.isNotEmpty()
                    binding.btnClearAll.isEnabled = rounds.isNotEmpty()

                    adapter.submitList(rounds)
                    binding.txtPlainTextAll.text = buildCopyAllText(rounds)
                    renderDisplayMode()
                }
            }
        }
    }

    private fun renderDisplayMode() {
        if (currentRounds.isEmpty()) {
            binding.emptyHistoryContainer.visibility = View.VISIBLE
            binding.recyclerHistory.visibility = View.GONE
            binding.scrollPlainText.visibility = View.GONE
        } else {
            binding.emptyHistoryContainer.visibility = View.GONE
            val plainMode = binding.switchPlainTextMode.isChecked
            binding.recyclerHistory.visibility = if (plainMode) View.GONE else View.VISIBLE
            binding.scrollPlainText.visibility = if (plainMode) View.VISIBLE else View.GONE
        }
    }

    private fun buildCopyAllText(rounds: List<RaceRound>): String {
        return rounds.mapIndexed { index, round ->
            round.toCopyableText(rowNumber = index + 1)
        }.joinToString("\n")
    }

    private fun copyTextToClipboard(label: String, text: String) {
        val clipboard = requireContext().getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
    }
}
