package com.example.qqtextreplacer

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences

/**
 * 规则的持久化与纯逻辑部分（解析、匹配与替换）。
 *
 * 纯函数不依赖 Android 框架，UI 进程与 QQ 注入进程共用同一套行为，也便于在 JVM 上做单元测试。
 */
object RuleManager {

    const val PREFS_NAME = "replace_rules"
    const val KEY_ENABLED = "enabled"
    const val KEY_MATCH_MODE = "match_mode"
    const val KEY_RULES_RAW = "rules_raw"
    const val KEY_PER_MESSAGE_ENABLED = "per_message_enabled"

    const val MODE_EXACT = "exact"
    const val MODE_CONTAINS = "contains"

    const val RULE_SEPARATOR = "=>"

    /** 没有读到任何有效规则时，Hook 使用的兜底测试规则。 */
    const val FALLBACK_TARGET = "测试123"
    const val FALLBACK_REPLACEMENT = "替换成功"
    val FALLBACK_RULE: Pair<String, String> = FALLBACK_TARGET to FALLBACK_REPLACEMENT

    /** 首次打开配置界面时展示的示例（整行注释，不会产生实际规则）。 */
    val SAMPLE_RULES_RAW = """
        # 每行一条规则，格式：原文=>替换后的文本
        # 空行和以 # 开头的行会被忽略
        # 示例：测试123=>我V你50
    """.trimIndent()

    /** 解析结果：有效规则（保持书写顺序）+ 无法识别的行号（从 1 开始）。 */
    data class RuleAnalysis(
        val rules: LinkedHashMap<String, String>,
        val invalidLineNumbers: List<Int>
    ) {
        val validCount: Int
            get() = rules.size

        val invalidCount: Int
            get() = invalidLineNumbers.size
    }

    data class ModuleConfig(
        val enabled: Boolean,
        val containsMode: Boolean,
        val perMessageEnabled: Boolean,
        val rulesRaw: String
    )

    data class SaveResult(
        val success: Boolean,
        /** true 表示通过 LSPosed 的 New XSharedPreferences 以 MODE_WORLD_READABLE 写入；false 表示回退到了私有模式。 */
        val usedWorldReadable: Boolean
    )

    /**
     * 解析规则文本。
     *
     * 规则格式：`原文=>替换后的文本`。以第一个 `=>` 分隔，因此替换文本里可以继续包含 `=>`；
     * 原文与替换文本会去掉首尾空白；替换文本允许为空（表示删除命中文本）。
     * 空行、`#` 开头的注释行被忽略；缺少 `=>` 或原文为空的行被视为非法行并跳过。
     * 原文重复时，后面的规则覆盖前面的规则。
     */
    fun parseRules(raw: String): Map<String, String> = analyzeRules(raw).rules

    fun analyzeRules(raw: String): RuleAnalysis {
        val rules = LinkedHashMap<String, String>()
        val invalidLines = ArrayList<Int>()

        raw.lineSequence().forEachIndexed { index, rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) {
                return@forEachIndexed
            }

            val separatorIndex = line.indexOf(RULE_SEPARATOR)
            if (separatorIndex < 0) {
                invalidLines += index + 1
                return@forEachIndexed
            }

            val target = line.substring(0, separatorIndex).trim()
            val replacement = line.substring(separatorIndex + RULE_SEPARATOR.length).trim()
            if (target.isEmpty()) {
                invalidLines += index + 1
                return@forEachIndexed
            }

            rules[target] = replacement
        }

        return RuleAnalysis(rules, invalidLines)
    }

    /**
     * 计算替换结果；无需替换时返回 null，调用方据此跳过对 `TextView` 的修改。
     *
     * - 精确模式：仅当整段文本与原文完全相等时替换。
     * - 包含模式：按规则书写顺序依次把文本里出现的原文全部替换；后一条规则会作用于前一条的结果。
     */
    fun replaceText(text: String, rules: Map<String, String>, containsMode: Boolean): String? {
        if (text.isEmpty() || rules.isEmpty()) {
            return null
        }

        if (!containsMode) {
            val replacement = rules[text] ?: return null
            return replacement.takeIf { it != text }
        }

        var result = text
        for ((target, replacement) in rules) {
            if (target.isNotEmpty() && result.contains(target)) {
                result = result.replace(target, replacement)
            }
        }
        return result.takeIf { it != text }
    }

    // 仅用于存放非敏感的替换规则；LSPosed 的 xposedsharedprefs 会把该文件重定向到共享目录。
    @SuppressLint("WorldReadableFiles")
    @Suppress("DEPRECATION")
    private const val WORLD_READABLE_MODE = Context.MODE_WORLD_READABLE

    /**
     * 读取配置供模块界面展示。
     *
     * 启用 LSPosed 的 xposedsharedprefs 后，`getSharedPreferences(..., MODE_WORLD_READABLE)` 会被重定向到
     * 共享目录且不会抛异常；未启用时回退到普通私有模式，保证界面本身仍可正常打开。
     */
    fun loadConfig(context: Context): ModuleConfig {
        val prefs = try {
            context.getSharedPreferences(PREFS_NAME, WORLD_READABLE_MODE)
        } catch (_: SecurityException) {
            context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        }

        val enabled = prefs.getBoolean(KEY_ENABLED, true)
        val containsMode = prefs.getString(KEY_MATCH_MODE, MODE_EXACT) == MODE_CONTAINS
        val perMessageEnabled = prefs.getBoolean(KEY_PER_MESSAGE_ENABLED, true)
        val rulesRaw = prefs.getString(KEY_RULES_RAW, null) ?: SAMPLE_RULES_RAW
        return ModuleConfig(enabled, containsMode, perMessageEnabled, rulesRaw)
    }

    /**
     * 保存配置。
     *
     * 优先使用 `MODE_WORLD_READABLE`，让 QQ 进程里的 XSharedPreferences 能读到规则；
     * 如果当前环境没有 LSPosed 接管（Android 7+ 会抛 SecurityException），则回退到私有模式并告知调用方。
     * 使用同步 `commit()`，确保界面提示“已保存”时规则文件已经落盘。
     */
    fun saveConfig(
        context: Context,
        enabled: Boolean,
        containsMode: Boolean,
        perMessageEnabled: Boolean,
        raw: String
    ): SaveResult {
        return try {
            val saved = write(context, WORLD_READABLE_MODE, enabled, containsMode, perMessageEnabled, raw)
            SaveResult(success = saved, usedWorldReadable = true)
        } catch (_: SecurityException) {
            val saved = try {
                write(context, Context.MODE_PRIVATE, enabled, containsMode, perMessageEnabled, raw)
            } catch (_: RuntimeException) {
                false
            }
            SaveResult(success = saved, usedWorldReadable = false)
        } catch (_: RuntimeException) {
            SaveResult(success = false, usedWorldReadable = false)
        }
    }

    private fun write(
        context: Context,
        mode: Int,
        enabled: Boolean,
        containsMode: Boolean,
        perMessageEnabled: Boolean,
        raw: String
    ): Boolean {
        val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, mode)
        return prefs.edit()
            .putBoolean(KEY_ENABLED, enabled)
            .putBoolean(KEY_PER_MESSAGE_ENABLED, perMessageEnabled)
            .putString(KEY_MATCH_MODE, if (containsMode) MODE_CONTAINS else MODE_EXACT)
            .putString(KEY_RULES_RAW, raw)
            .commit()
    }
}
