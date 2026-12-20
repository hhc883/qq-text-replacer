package com.example.qqtextreplacer

import android.util.Base64
import android.view.View
import dalvik.system.InMemoryDexClassLoader
import de.robv.android.xposed.XposedBridge
import java.lang.reflect.Constructor
import java.nio.ByteBuffer

/**
 * 加载并实例化注入到 QQ 长按菜单的「修改这条」菜单项。
 *
 * 菜单项子类 `EditableMessageMenuItem extends com.tencent.qqnt.aio.menu.ui.f` 被预先编译成一个
 * 约 1.3 KB 的独立 dex，内嵌在 [MenuHelperDexData] 中。运行时用 QQ 的 ClassLoader 作为父加载器
 * 创建 InMemoryDexClassLoader，因此它可以链接到 QQ 真实的菜单项基类；若 QQ 版本结构变化，
 * 这里会捕获异常并仅关闭逐条修改能力，不影响全局文本替换。
 */
internal object MenuHelperLoader {

    private const val TAG = "QQTextReplacer"
    const val HELPER_CLASS_NAME = "com.example.qqtextreplacer.helper.EditableMessageMenuItem"
    private const val AIO_MSG_CLASS_NAME = "com.tencent.mobileqq.aio.msg.AIOMsgItem"
    private const val MENU_TITLE = "修改这条"

    @Volatile
    private var attempted = false

    @Volatile
    private var helperClass: Class<*>? = null

    @Volatile
    private var helperConstructor: Constructor<*>? = null

    @Volatile
    private var loadFailure: String? = null

    @Volatile
    private var createFailureLogged = false

    fun preload(qqClassLoader: ClassLoader) {
        ensureLoaded(qqClassLoader)
    }

    fun isOurItem(item: Any?): Boolean = item != null && item.javaClass.name == HELPER_CLASS_NAME

    fun failureMessage(): String? = loadFailure

    @Synchronized
    private fun ensureLoaded(qqClassLoader: ClassLoader): Class<*>? {
        if (attempted) return helperClass
        attempted = true
        try {
            val dexBytes = Base64.decode(MenuHelperDexData.DEX_BASE64, Base64.DEFAULT)
            val loader = InMemoryDexClassLoader(ByteBuffer.wrap(dexBytes), qqClassLoader)
            val cls = Class.forName(HELPER_CLASS_NAME, true, loader)
            helperClass = cls
            log("menu helper loaded (superclass=${cls.superclass?.name})")
        } catch (t: Throwable) {
            loadFailure = "${t.javaClass.simpleName}: ${t.message}"
            log("menu helper unavailable on this QQ version: $loadFailure")
        }
        return helperClass
    }

    /**
     * 创建一个类型为 QQ 菜单项基类（com.tencent.qqnt.aio.menu.ui.f）的对象。
     * [action] 必须实现 java.lang.Runnable；helper dex 只通过 Runnable 回调模块代码。
     */
    fun createMenuItem(
        qqClassLoader: ClassLoader,
        msgItem: Any,
        iconResId: Int,
        action: Runnable
    ): Any? {
        val cls = ensureLoaded(qqClassLoader) ?: return null
        return try {
            val ctor = helperConstructor ?: run {
                val msgClass = Class.forName(AIO_MSG_CLASS_NAME, false, qqClassLoader)
                cls.getConstructor(
                    msgClass,
                    String::class.java,
                    Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType,
                    Runnable::class.java
                ).also { helperConstructor = it }
            }
            ctor.newInstance(msgItem, MENU_TITLE, iconResId, View.generateViewId(), action)
        } catch (t: Throwable) {
            if (!createFailureLogged) {
                createFailureLogged = true
                log("create menu item failed: ${t.javaClass.simpleName}: ${t.message}")
            }
            null
        }
    }

    private fun log(message: String) {
        try {
            XposedBridge.log("$TAG: $message")
        } catch (_: Throwable) {
            // ignore logging failures
        }
    }
}
