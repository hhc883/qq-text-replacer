package com.example.qqtextreplacer

import android.content.Context
import de.robv.android.xposed.XposedBridge
import org.json.JSONObject
import java.io.File

/**
 * 逐条消息覆盖记录的本地持久化。
 *
 * 记录保存在 QQ 自己的应用私有目录（filesDir/qq_text_replacer_overrides.json），
 * 与 QQ 数据库和聊天记录完全独立；卸载 QQ 或清除 QQ 数据时会一并消失。
 * 键为 `chatType:peerUid:msgId`，值为要显示的新文本。
 *
 * 只在长按菜单构建、点击、气泡绑定时访问内存 Map；写文件只发生在用户点击“保存/恢复原样”时。
 */
internal object MessageOverrideStore {

    private const val TAG = "QQTextReplacer"
    private const val FILE_NAME = "qq_text_replacer_overrides.json"

    private val overrides = HashMap<String, String>()
    private var loaded = false

    @Synchronized
    fun get(context: Context, key: String): String? {
        ensureLoaded(context)
        return overrides[key]
    }

    /** 写入并落盘；落盘失败会回滚内存中的修改。 */
    @Synchronized
    fun put(context: Context, key: String, value: String): Boolean {
        ensureLoaded(context)
        val previous = overrides.put(key, value)
        if (persist(context)) return true
        if (previous == null) overrides.remove(key) else overrides[key] = previous
        return false
    }

    /** 删除并落盘；落盘失败会回滚内存中的修改。 */
    @Synchronized
    fun remove(context: Context, key: String): Boolean {
        ensureLoaded(context)
        val previous = overrides.remove(key) ?: return true
        if (persist(context)) return true
        overrides[key] = previous
        return false
    }

    @Synchronized
    private fun ensureLoaded(context: Context) {
        if (loaded) return
        loaded = true
        val file = storeFile(context)
        if (!file.exists()) return
        try {
            val json = JSONObject(file.readText(Charsets.UTF_8))
            val keys = json.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val value = json.optString(key, "")
                if (value.isNotEmpty()) {
                    overrides[key] = value
                }
            }
        } catch (t: Throwable) {
            log("override file unreadable, starting empty: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun persist(context: Context): Boolean {
        val file = storeFile(context)
        val temp = File(file.parentFile, "$FILE_NAME.tmp")
        return try {
            val json = JSONObject()
            for ((key, value) in overrides) {
                json.put(key, value)
            }
            val text = json.toString()
            temp.writeText(text, Charsets.UTF_8)
            if (!temp.renameTo(file)) {
                file.writeText(text, Charsets.UTF_8)
                temp.delete()
            }
            true
        } catch (t: Throwable) {
            log("failed to persist overrides: ${t.javaClass.simpleName}: ${t.message}")
            try {
                temp.delete()
            } catch (_: Throwable) {
                // ignore
            }
            false
        }
    }

    private fun storeFile(context: Context): File {
        val appContext = context.applicationContext ?: context
        return File(appContext.filesDir, FILE_NAME)
    }

    private fun log(message: String) {
        try {
            XposedBridge.log("$TAG: $message")
        } catch (_: Throwable) {
            // ignore logging failures
        }
    }
}
