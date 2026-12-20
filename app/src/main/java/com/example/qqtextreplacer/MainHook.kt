package com.example.qqtextreplacer

import android.widget.TextView
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XSharedPreferences
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage

/**
 * LSPosed 入口：仅在 QQ 主进程中 Hook `TextView.setText`，在文本真正渲染前做本地替换。
 *
 * 设计约束：
 * - 规则只在进程启动时读取一次并缓存为不可变 Map，`setText` 回调内没有任何磁盘 IO 或日志输出；
 * - 不修改 QQ 数据库、网络请求或 NTQQ 内部类，只在内存中改写传给 `TextView` 的文本；
 * - 同一线程内嵌套的 `setText` 调用会被去重，避免两个重载同时命中导致规则被重复套用。
 */
class MainHook : IXposedHookLoadPackage {

    private data class HookConfig(
        val enabled: Boolean,
        val containsMode: Boolean,
        val perMessageEnabled: Boolean,
        val rules: Map<String, String>,
        val usingFallbackRule: Boolean
    )

    @Volatile
    private var config: HookConfig = HookConfig(
        enabled = false,
        containsMode = false,
        perMessageEnabled = false,
        rules = emptyMap(),
        usingFallbackRule = false
    )

    /**
     * 记录当前线程进入 `setText` Hook 的嵌套深度。
     * 单参数 `setText(CharSequence)` 内部会继续调用双参数重载，两层回调都进入 before/after，
     * 因此只在最外层（深度为 0）执行替换，内层直接跳过，保证每条规则只作用一次。
     */
    private val hookDepth = object : ThreadLocal<Int>() {
        override fun initialValue(): Int = 0
    }

    override fun handleLoadPackage(lpparam: XC_LoadPackage.LoadPackageParam) {
        if (lpparam.packageName != QQ_PACKAGE) return
        if (lpparam.classLoader == null) {
            log("classLoader is null, skip hooking")
            return
        }

        config = readConfig()
        val current = config
        PerMessageEditRuntime.moduleEnabled = current.enabled
        PerMessageEditRuntime.perMessageEnabled = current.perMessageEnabled
        PerMessageEditRuntime.globalTransform = { text ->
            val snapshot = config
            if (snapshot.enabled) {
                RuleManager.replaceText(text, snapshot.rules, snapshot.containsMode)
            } else {
                null
            }
        }
        log(
            "config loaded: enabled=${current.enabled}, contains=${current.containsMode}, " +
                "perMessage=${current.perMessageEnabled}, rules=${current.rules.size}" +
                if (current.usingFallbackRule) " (built-in test rule)" else ""
        )

        installTextHooks()

        if (current.perMessageEnabled) {
            try {
                PerMessageEditHook(lpparam).install()
            } catch (t: Throwable) {
                log("per-message edit install failed: ${t.javaClass.simpleName}: ${t.message}")
            }
        } else {
            log("per-message edit disabled in settings")
        }
    }

    private fun readConfig(): HookConfig {
        var enabled = true
        var containsMode = false
        var perMessageEnabled = true
        var raw = ""
        var prefsReadable = false

        try {
            val prefs = XSharedPreferences(BuildConfig.APPLICATION_ID, RuleManager.PREFS_NAME)
            prefs.reload()
            prefsReadable = prefs.file.canRead()
            if (prefsReadable) {
                enabled = prefs.getBoolean(RuleManager.KEY_ENABLED, true)
                containsMode = prefs.getString(RuleManager.KEY_MATCH_MODE, RuleManager.MODE_EXACT) ==
                    RuleManager.MODE_CONTAINS
                perMessageEnabled = prefs.getBoolean(RuleManager.KEY_PER_MESSAGE_ENABLED, true)
                raw = prefs.getString(RuleManager.KEY_RULES_RAW, "") ?: ""
            }
        } catch (t: Throwable) {
            log("failed to read shared preferences: ${t.javaClass.simpleName}: ${t.message}")
        }

        if (!prefsReadable) {
            log("shared preferences unavailable, fall back to defaults (built-in test rule)")
        }

        val parsedRules = RuleManager.parseRules(raw)
        val usingFallbackRule = parsedRules.isEmpty()
        val effectiveRules: Map<String, String> =
            if (usingFallbackRule) mapOf(RuleManager.FALLBACK_RULE) else parsedRules

        return HookConfig(
            enabled = enabled,
            containsMode = containsMode,
            perMessageEnabled = perMessageEnabled,
            rules = effectiveRules,
            usingFallbackRule = usingFallbackRule
        )
    }

    private fun installTextHooks() {
        val callback = ReplacementCallback()
        var installed = 0

        try {
            XposedHelpers.findAndHookMethod(
                TextView::class.java,
                "setText",
                CharSequence::class.java,
                TextView.BufferType::class.java,
                callback
            )
            installed++
        } catch (t: Throwable) {
            log("hook setText(CharSequence, BufferType) failed: ${t.javaClass.simpleName}: ${t.message}")
        }

        try {
            XposedHelpers.findAndHookMethod(
                TextView::class.java,
                "setText",
                CharSequence::class.java,
                callback
            )
            installed++
        } catch (t: Throwable) {
            log("hook setText(CharSequence) failed: ${t.javaClass.simpleName}: ${t.message}")
        }

        log("installed $installed/2 TextView.setText hooks")
        if (installed == 0) {
            log("no TextView hook was installed; replacement will not work")
        }
    }

    private inner class ReplacementCallback : XC_MethodHook() {

        override fun beforeHookedMethod(param: MethodHookParam) {
            val depth = hookDepth.get() ?: 0
            hookDepth.set(depth + 1)
            if (depth > 0) return

            try {
                val current = config
                if (!current.enabled || current.rules.isEmpty()) return

                val original = param.args[0] as? CharSequence ?: return
                val text = original.toString()

                // 逐条修改直接刷新气泡时绕过全部替换；有逐条覆盖的消息在绑定期间让逐条文本优先。
                if (PerMessageEditRuntime.isBypassed()) return
                if (PerMessageEditRuntime.shouldSuppressGlobalRules(text)) return

                val replaced = RuleManager.replaceText(
                    text = text,
                    rules = current.rules,
                    containsMode = current.containsMode
                ) ?: return

                param.args[0] = replaced
            } catch (_: Throwable) {
                // 任何规则侧异常都不应影响 QQ 正常绘制文字；此处刻意保持静默、不刷日志。
            }
        }

        override fun afterHookedMethod(param: MethodHookParam) {
            val depth = hookDepth.get() ?: 0
            if (depth > 0) {
                hookDepth.set(depth - 1)
            }
        }
    }

    private fun log(message: String) {
        XposedBridge.log("$TAG: $message")
    }

    companion object {
        private const val TAG = "QQTextReplacer"
        const val QQ_PACKAGE = "com.tencent.mobileqq"
    }
}
