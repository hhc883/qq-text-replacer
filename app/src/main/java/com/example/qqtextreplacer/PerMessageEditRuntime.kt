package com.example.qqtextreplacer

import android.view.View
import java.util.ArrayDeque

/**
 * 逐条修改与全局规则替换之间的线程内协调状态。
 *
 * - 气泡绑定期间在栈里压入当前消息的 Binding，绑定结束后弹出；
 * - TextView Hook 只读取栈顶，判断是否要跳过全局规则（逐条覆盖优先）；
 * - `bypass` 用于弹窗保存后直接 setText 刷新气泡，避免再次进入替换逻辑。
 */
internal object PerMessageEditRuntime {

    data class Binding(
        val msgKey: String,
        val originalText: String,
        val overrideText: String?,
        val rootView: View?
    )

    /** 用 getter 而不是静态字段持有，避免 Lint 把含 View 类型的对象判定为静态 Context 泄漏。 */
    val EMPTY_BINDING: Binding
        get() = Binding("", "", null, null)

    private val bindingStack = object : ThreadLocal<ArrayDeque<Binding>>() {
        override fun initialValue(): ArrayDeque<Binding> = ArrayDeque()
    }

    private val bypass = object : ThreadLocal<Boolean>() {
        override fun initialValue(): Boolean = false
    }

    @Volatile
    var moduleEnabled: Boolean = true

    @Volatile
    var perMessageEnabled: Boolean = false

    /** 在当前全局规则下，原文会被替换成什么；没有命中返回 null。 */
    @Volatile
    var globalTransform: ((String) -> String?)? = null

    fun isHookActive(): Boolean = moduleEnabled && perMessageEnabled

    private fun stack(): ArrayDeque<Binding> {
        return bindingStack.get() ?: ArrayDeque<Binding>().also { bindingStack.set(it) }
    }

    fun pushBinding(binding: Binding) {
        stack().addLast(binding)
    }

    fun popBinding(): Binding? {
        val stack = stack()
        return if (stack.isEmpty()) null else stack.removeLast()
    }

    fun peekBinding(): Binding? = stack().peekLast()

    fun isBypassed(): Boolean = bypass.get() == true

    fun setBypassed(value: Boolean) {
        bypass.set(value)
    }

    /** 当前正在绑定的消息有逐条覆盖，且传入文本正是消息原文：跳过全局规则，让逐条覆盖生效。 */
    fun shouldSuppressGlobalRules(input: String): Boolean {
        val binding = peekBinding() ?: return false
        return binding.overrideText != null && input == binding.originalText
    }
}
