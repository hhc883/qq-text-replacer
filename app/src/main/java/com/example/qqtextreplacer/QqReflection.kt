package com.example.qqtextreplacer

import java.lang.reflect.Field
import java.lang.reflect.Method
import java.util.concurrent.ConcurrentHashMap

/**
 * 反射读取 QQ 消息对象的工具。QQ 内部类不在本模块的编译依赖里，因此全部通过反射/缓存字段访问。
 * 这里只读取消息内容用于本地显示，不写回 MsgRecord，也不会改动 QQ 数据库。
 */
internal object QqReflection {

    data class EditableMessage(
        /** 会话 + 消息 ID 组成的稳定键。 */
        val msgKey: String,
        /** 消息的原始纯文本，用作匹配当前气泡内容的依据。 */
        val originalText: String,
        val msgRecord: Any,
        val msgItem: Any
    )

    private val fieldCache = ConcurrentHashMap<String, Field>()
    private val missingFields: MutableSet<String> = ConcurrentHashMap.newKeySet()
    private val methodCache = ConcurrentHashMap<String, Method>()

    private fun findField(clazz: Class<*>, name: String): Field? {
        val key = clazz.name + "#" + name
        fieldCache[key]?.let { return it }
        if (key in missingFields) return null

        var current: Class<*>? = clazz
        while (current != null && current != Any::class.java) {
            try {
                val field = current.getDeclaredField(name)
                field.isAccessible = true
                fieldCache[key] = field
                return field
            } catch (_: NoSuchFieldException) {
                // continue with superclass
            } catch (_: Throwable) {
                missingFields.add(key)
                return null
            }
            current = current.superclass
        }
        missingFields.add(key)
        return null
    }

    /** 只读取字段（含父类），字段不存在时返回 null。 */
    fun fieldOrNull(target: Any, name: String): Any? {
        val field = findField(target.javaClass, name) ?: return null
        return try {
            field.get(target)
        } catch (_: Throwable) {
            null
        }
    }

    /** 先读字段，再尝试无参 getter（getXxx / isXxx / 同名方法）。 */
    fun memberOrNull(target: Any, name: String): Any? {
        val direct = fieldOrNull(target, name)
        if (direct != null) return direct

        val capitalized = name.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
        for (candidate in listOf("get$capitalized", "is$capitalized", name)) {
            try {
                val method = target.javaClass.getMethod(candidate)
                if (method.parameterTypes.isEmpty()) {
                    method.isAccessible = true
                    val value = method.invoke(target)
                    if (value != null) return value
                }
            } catch (_: Throwable) {
                // try next candidate
            }
        }
        return null
    }

    /** 调用公开的无参方法，失败时返回 null。 */
    fun invokeNoArg(target: Any?, methodName: String): Any? {
        if (target == null) return null
        val key = target.javaClass.name + "#" + methodName + "()"
        return try {
            val method = methodCache.getOrPut(key) {
                target.javaClass.getMethod(methodName).also { it.isAccessible = true }
            }
            if (method.parameterTypes.isNotEmpty()) null else method.invoke(target)
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * 把 AIOMsgItem 解析为可逐条编辑的纯文本消息；非纯文本（图片、文件、卡片、回复等）返回 null。
     * 纯文本消息的 elements 中每个元素都只有 textElement，把所有 content 拼起来即可。
     */
    fun describeEditableMessage(msgItem: Any?): EditableMessage? {
        if (msgItem == null) return null
        val record = memberOrNull(msgItem, "msgRecord") ?: return null
        val msgId = (memberOrNull(record, "msgId") as? Number)?.toLong() ?: return null
        val chatType = (memberOrNull(record, "chatType") as? Number)?.toInt() ?: 0
        val peerUid = memberOrNull(record, "peerUid") as? String ?: ""
        val elements = memberOrNull(record, "elements") as? List<*> ?: return null
        val text = extractPlainText(elements) ?: return null
        return EditableMessage(
            msgKey = "$chatType:$peerUid:$msgId",
            originalText = text,
            msgRecord = record,
            msgItem = msgItem
        )
    }

    private fun extractPlainText(elements: List<*>): String? {
        if (elements.isEmpty()) return null
        val builder = StringBuilder()
        for (element in elements) {
            if (element == null) return null
            val textElement = memberOrNull(element, "textElement") ?: return null
            val content = memberOrNull(textElement, "content") as? String ?: return null
            builder.append(content)
        }
        return builder.toString().takeIf { it.isNotEmpty() }
    }
}
