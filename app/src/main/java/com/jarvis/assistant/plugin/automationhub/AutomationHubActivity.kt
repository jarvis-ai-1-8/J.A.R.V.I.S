package com.jarvis.assistant.plugin.automationhub

import android.os.Bundle
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.jarvis.assistant.databinding.ActivityAutomationHubBinding
import com.jarvis.assistant.plugin.router.DefaultPluginRouterBackend
import com.jarvis.assistant.plugin.router.PluginRouter
import com.jarvis.assistant.plugin.runtime.PluginManager
import com.jarvis.assistant.plugin.runtime.SharedPrefsPluginStateStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class AutomationHubActivity : AppCompatActivity() {

    private lateinit var binding: ActivityAutomationHubBinding
    private lateinit var pluginManager: PluginManager
    private lateinit var engine: AutomationHubEngine
    private lateinit var logStore: AutomationHubLogStore

    private val workflows = AutomationWorkflowCatalog.all()
    private val inputViews = linkedMapOf<String, EditText>()
    private var currentRunId: String? = null
    private var runJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        com.jarvis.assistant.util.ThemeManager.applyTheme(this)
        super.onCreate(savedInstanceState)
        binding = ActivityAutomationHubBinding.inflate(layoutInflater)
        setContentView(binding.root)
        com.jarvis.assistant.util.ThemeManager.applyDynamicBackground(binding.root)

        pluginManager = PluginManager(SharedPrefsPluginStateStore(applicationContext))
        val backend = DefaultPluginRouterBackend(applicationContext)
        val router = PluginRouter(backend)
        logStore = AutomationHubLogStore(SharedPrefsAutomationHubStore(applicationContext))
        engine = AutomationHubEngine(pluginManager, router, backend, logStore)

        binding.btnBack.setOnClickListener { finish() }
        binding.btnRunWorkflow.setOnClickListener { onRunClicked() }
        binding.btnCancelRun.setOnClickListener { onCancelClicked() }
        binding.btnClearLogs.setOnClickListener {
            logStore.clear()
            renderLogs()
            binding.tvRunStatus.text = "Logs cleared."
        }

        setupWorkflowSpinner()
        renderLogs()
    }

    private fun setupWorkflowSpinner() {
        val names = workflows.map { it.name }
        val adapter = ArrayAdapter(this, android.R.layout.simple_spinner_item, names)
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        binding.spinnerWorkflow.adapter = adapter
        binding.spinnerWorkflow.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                renderWorkflow(workflows[position])
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        if (workflows.isNotEmpty()) renderWorkflow(workflows[0])
    }

    private fun selectedWorkflow(): HubWorkflowDefinition = workflows[binding.spinnerWorkflow.selectedItemPosition.coerceIn(0, workflows.lastIndex)]

    private fun renderWorkflow(workflow: HubWorkflowDefinition) {
        binding.tvWorkflowDescription.text = buildString {
            append(workflow.description)
            append("\n\nRequired plugins: ")
            append(workflow.requiredPluginIds.joinToString(", "))
            append("\nSteps: ")
            append(workflow.steps.joinToString(" → ") { it.title })
            if (workflow.sensitive) append("\nSensitive: requires explicit Boss confirmation.")
        }
        binding.layoutInputs.removeAllViews()
        inputViews.clear()
        for (input in workflow.inputs) {
            val label = TextView(this).apply {
                text = input.label + if (input.required) " *" else ""
                setTextColor(binding.tvWorkflowDescription.currentTextColor)
                textSize = 13f
            }
            val et = EditText(this).apply {
                hint = input.hint
                setTextColor(binding.tvRunStatus.currentTextColor)
                setHintTextColor(binding.tvWorkflowDescription.currentTextColor)
            }
            val lp = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
            lp.topMargin = 8
            binding.layoutInputs.addView(label)
            binding.layoutInputs.addView(et, lp)
            inputViews[input.key] = et
        }
    }

    private fun collectInputs(): Map<String, String> {
        return inputViews.mapValues { it.value.text?.toString()?.trim().orEmpty() }.filterValues { it.isNotBlank() }
    }

    private fun onRunClicked() {
        val workflow = selectedWorkflow()
        val inputs = collectInputs()
        val request = HubRunRequest(workflowId = workflow.id, inputs = inputs, confirmed = false)
        val validation = engine.validate(request)
        if (!validation.ok) {
            MaterialAlertDialogBuilder(this)
                .setTitle("Cannot run workflow")
                .setMessage(validation.errors.joinToString("\n"))
                .setPositiveButton("OK", null)
                .show()
            return
        }

        val summary = buildString {
            append("Run '${workflow.name}'?\n\n")
            append("This workflow will:\n")
            workflow.steps.forEachIndexed { i, step -> append("${i + 1}. ${step.title} (${step.pluginId})\n") }
            append("\nInputs:\n")
            if (inputs.isEmpty()) append("- none\n") else inputs.forEach { (k, v) -> append("- $k: ${v.take(120)}\n") }
            append("\nOnly approved built-in steps will run. No arbitrary code/URLs will be executed.")
            append("\nBoss confirmation is required before sensitive actions are executed.")
        }

        MaterialAlertDialogBuilder(this)
            .setTitle("Boss confirmation required")
            .setMessage(summary)
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Confirm & Run") { _, _ ->
                startRun(workflow, inputs)
            }
            .show()
    }

    private fun startRun(workflow: HubWorkflowDefinition, inputs: Map<String, String>) {
        if (runJob?.isActive == true) {
            Toast.makeText(this, "A workflow is already running.", Toast.LENGTH_SHORT).show()
            return
        }
        binding.tvRunStatus.text = "Starting '${workflow.name}'..."
        runJob = lifecycleScope.launch {
            val record = withContext(Dispatchers.IO) {
                engine.run(HubRunRequest(workflowId = workflow.id, inputs = inputs, confirmed = true))
            }
            currentRunId = record.runId
            renderRun(record)
            renderLogs()
        }
    }

    private fun onCancelClicked() {
        val runId = currentRunId
        if (runId == null) {
            Toast.makeText(this, "No active run to cancel.", Toast.LENGTH_SHORT).show()
            return
        }
        val cancelled = engine.cancel(runId)
        if (cancelled) {
            binding.tvRunStatus.text = "Cancellation requested for run $runId..."
        } else {
            Toast.makeText(this, "Run is not active.", Toast.LENGTH_SHORT).show()
        }
    }

    private fun renderRun(record: HubRunRecord) {
        val timeFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        binding.tvRunStatus.text = buildString {
            append("Workflow: ${record.workflowName}\n")
            append("Run ID: ${record.runId}\n")
            append("Status: ${record.status}\n")
            append("Started: ${timeFmt.format(Date(record.startedAtMs))}\n")
            record.finishedAtMs?.let { append("Finished: ${timeFmt.format(Date(it))}\n") }
            append("Message: ${record.message}\n")
            if (record.stepLogs.isNotEmpty()) {
                append("\nSteps:\n")
                record.stepLogs.forEachIndexed { index, step ->
                    append("${index + 1}. ${step.title} — ${step.status}: ${step.message}\n")
                }
            }
            if (record.resultSummary.isNotEmpty()) {
                append("\nSummary: ${record.resultSummary}\n")
            }
        }
    }

    private fun renderLogs() {
        val records = logStore.list()
        if (records.isEmpty()) {
            binding.tvExecutionLogs.text = "No logs yet."
            return
        }
        val timeFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
        binding.tvExecutionLogs.text = records.take(10).joinToString("\n\n") { rec ->
            buildString {
                append("[${timeFmt.format(Date(rec.startedAtMs))}] ${rec.workflowName}\n")
                append("Status: ${rec.status} — ${rec.message}")
                if (rec.stepLogs.isNotEmpty()) {
                    append("\n")
                    append(rec.stepLogs.joinToString("\n") { " - ${it.title}: ${it.status}" })
                }
            }
        }
    }
}
