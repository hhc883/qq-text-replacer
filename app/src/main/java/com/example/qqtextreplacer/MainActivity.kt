package com.example.qqtextreplacer

import android.content.Context
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.AppCompatButton
import androidx.appcompat.widget.SwitchCompat
import androidx.core.content.ContextCompat

/**
 * 极简单页配置界面：总开关、匹配模式、规则编辑与保存。
 */
class MainActivity : AppCompatActivity() {

    private lateinit var switchEnabled: SwitchCompat
    private lateinit var switchContains: SwitchCompat
    private lateinit var switchPerMessage: SwitchCompat
    private lateinit var editRules: EditText
    private lateinit var textRuleCount: TextView
    private lateinit var textValidation: TextView
    private lateinit var buttonSave: AppCompatButton
    private lateinit var textSaveStatus: TextView

    private val rulesWatcher = object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
        override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
        override fun afterTextChanged(s: Editable?) {
            refreshRuleSummary()
            clearSaveStatus()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        switchEnabled = findViewById(R.id.switch_enabled)
        switchContains = findViewById(R.id.switch_contains)
        switchPerMessage = findViewById(R.id.switch_per_message)
        editRules = findViewById(R.id.et_rules)
        textRuleCount = findViewById(R.id.tv_rule_count)
        textValidation = findViewById(R.id.tv_validation)
        buttonSave = findViewById(R.id.btn_save)
        textSaveStatus = findViewById(R.id.tv_save_status)

        val config = RuleManager.loadConfig(this)
        switchEnabled.isChecked = config.enabled
        switchContains.isChecked = config.containsMode
        switchPerMessage.isChecked = config.perMessageEnabled
        editRules.setText(config.rulesRaw)
        editRules.setSelection(editRules.text?.length ?: 0)
        refreshRuleSummary()

        editRules.addTextChangedListener(rulesWatcher)
        switchEnabled.setOnCheckedChangeListener { _, _ -> clearSaveStatus() }
        switchContains.setOnCheckedChangeListener { _, _ -> clearSaveStatus() }
        switchPerMessage.setOnCheckedChangeListener { _, _ -> clearSaveStatus() }
        buttonSave.setOnClickListener { saveRules() }
    }

    private fun refreshRuleSummary() {
        val analysis = RuleManager.analyzeRules(editRules.text?.toString().orEmpty())
        textRuleCount.text = getString(R.string.rule_count, analysis.validCount)

        when {
            analysis.invalidCount > 0 && analysis.validCount == 0 -> {
                showValidation(
                    getString(
                        R.string.validation_invalid_all,
                        analysis.invalidLineNumbers.joinToString("、")
                    )
                )
            }

            analysis.invalidCount > 0 -> {
                showValidation(
                    getString(
                        R.string.validation_invalid_lines,
                        analysis.invalidLineNumbers.joinToString("、")
                    )
                )
            }

            analysis.validCount == 0 -> showValidation(getString(R.string.validation_empty_fallback))

            else -> textValidation.visibility = View.GONE
        }
    }

    private fun showValidation(message: String) {
        textValidation.visibility = View.VISIBLE
        textValidation.setTextColor(ContextCompat.getColor(this, R.color.warning_text))
        textValidation.text = message
    }

    private fun saveRules() {
        val enabled = switchEnabled.isChecked
        val containsMode = switchContains.isChecked
        val perMessageEnabled = switchPerMessage.isChecked
        val raw = editRules.text?.toString().orEmpty()
        val analysis = RuleManager.analyzeRules(raw)

        val result = RuleManager.saveConfig(
            this, enabled, containsMode, perMessageEnabled, raw
        )
        hideKeyboard()

        textSaveStatus.visibility = View.VISIBLE
        when {
            !result.success -> {
                textSaveStatus.setTextColor(ContextCompat.getColor(this, R.color.error_text))
                textSaveStatus.setText(R.string.save_status_failed)
                Toast.makeText(this, R.string.toast_save_failed, Toast.LENGTH_LONG).show()
            }

            !result.usedWorldReadable -> {
                textSaveStatus.setTextColor(ContextCompat.getColor(this, R.color.warning_text))
                textSaveStatus.setText(R.string.save_status_private_fallback)
                Toast.makeText(this, R.string.toast_saved_private_fallback, Toast.LENGTH_LONG).show()
            }

            analysis.validCount == 0 -> {
                textSaveStatus.setTextColor(ContextCompat.getColor(this, R.color.warning_text))
                textSaveStatus.setText(R.string.save_status_saved_no_rules)
                Toast.makeText(this, R.string.toast_saved, Toast.LENGTH_SHORT).show()
            }

            else -> {
                textSaveStatus.setTextColor(ContextCompat.getColor(this, R.color.success_text))
                textSaveStatus.text = getString(R.string.save_status_saved, analysis.validCount)
                Toast.makeText(this, R.string.toast_saved, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun clearSaveStatus() {
        textSaveStatus.visibility = View.GONE
    }

    private fun hideKeyboard() {
        editRules.clearFocus()
        val inputMethodManager =
            getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        inputMethodManager.hideSoftInputFromWindow(editRules.windowToken, 0)
    }
}
