package com.example.qqtextreplacer

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.ContextWrapper
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.lang.ref.WeakReference
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap

/**
 * 逐条消息修改（长按菜单 ->「修改这条」）。
 *
 * 目标：在当前 NTQQ（公开资料对应 9.2.90 - 9.3.85）的 AIO 聊天界面里，长按一条文本消息，
 * 在原有长按菜单中追加「修改这条」，弹窗输入新文本后：
 * - 只把该条消息当前气泡里的 TextView 改成新文本；
 * - 记录写入 QQ 私有目录下的独立 JSON 文件，之后滚动/重进会话/重启 QQ 仍然生效；
 * - 随时可在同一弹窗里点「恢复原样」清除这条覆盖；
 * - 全程不修改 MsgRecord、数据库、网络请求或发送内容。
 *
 * Hook 点：
 * 1. `QQCustomMenuExpandableLayout.setMenu(c, View)`：在菜单展示前往菜单对象的 List 字段里插入自定义项
 *    （若该类/方法不存在，则退回 QAuxiliary 使用的 BaseContentComponent 菜单列表方案）；
 * 2. `AIOBubbleMsgItemVB.handleUIState(uiState)`（旧版为 `(int, AIOMsgItem, List, Bundle)`）：
 *    绑定气泡前查覆盖记录，绑定结束后只替换气泡内与原文相同的那个 TextView。
 * 3. `Instrumentation.callActivityOnResume`：记录当前前台 Activity，作为弹窗 Context 的兜底。
 *
 * 所有 Hook 均吞掉异常并只记录一次日志，版本不匹配时不会影响 QQ 正常使用与全局规则替换。
 */
internal class PerMessageEditHook(private val lpparam: XC_LoadPackage.LoadPackageParam) {

    private val classLoader: ClassLoader = lpparam.classLoader

    @Volatile
    private var currentActivity: WeakReference<Activity>? = null

    /** msgKey -> 气泡根视图；仅主线程访问，用最近使用顺序限制容量。 */
    private val bubbleViews = object : LinkedHashMap<String, WeakReference<View>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, WeakReference<View>>?): Boolean {
            return size > MAX_BUBBLE_VIEWS
        }
    }

    private var loggedMenuLayoutInjected = false
    private var loggedMenuComponentInjected = false
    private var loggedMenuInjectFailure = false

    fun install() {
        MenuHelperLoader.preload(classLoader)
        val helperError = MenuHelperLoader.failureMessage()
        if (helperError != null) {
            log("per-message edit unavailable: menu helper incompatible with this QQ version ($helperError)")
            return
        }

        installActivityTracker()
        val bubbleHooked = installBubbleBindHooks()
        val menuLayoutHooked = installMenuLayoutHook()
        // 主路径可用时不再重复挂 BaseContentComponent，避免同一条消息被注入两次。
        val componentFallbackHooked = if (menuLayoutHooked) false else installMenuComponentHook()
        log(
            "per-message hooks: bubble=$bubbleHooked, menuLayout=$menuLayoutHooked, " +
                "componentFallback=$componentFallbackHooked"
        )
    }

    // ---------------------------------------------------------------------------------------------
    // Activity tracking
    // ---------------------------------------------------------------------------------------------

    private fun installActivityTracker() {
        try {
            val instrumentation = XposedHelpers.findClass("android.app.Instrumentation", classLoader)
            XposedHelpers.findAndHookMethod(
                instrumentation,
                "callActivityOnResume",
                Activity::class.java,
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val activity = param.args.getOrNull(0) as? Activity ?: return
                        currentActivity = WeakReference(activity)
                    }
                }
            )
        } catch (t: Throwable) {
            log("activity tracker unavailable: ${describe(t)}")
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Bubble binding -> apply per-message override
    // ---------------------------------------------------------------------------------------------

    private fun installBubbleBindHooks(): Boolean {
        return try {
            val viewBinderClass = XposedHelpers.findClass(VIEW_BINDER_CLASS, classLoader)
            val msgClass = XposedHelpers.findClass(AIO_MSG_CLASS, classLoader)

            val handleUIState = viewBinderClass.declaredMethods.firstOrNull { method ->
                method.name == "handleUIState" && method.parameterTypes.isNotEmpty()
            }
            if (handleUIState != null) {
                XposedBridge.hookMethod(
                    handleUIState,
                    BubbleBindCallback(fromUiState = true, msgClass = msgClass)
                )
                log("bubble hook: handleUIState(${handleUIState.parameterTypes[0].name})")
                return true
            }

            val legacyBind = viewBinderClass.declaredMethods.firstOrNull { method ->
                val params = method.parameterTypes
                method.returnType == Void.TYPE &&
                    params.size == 4 &&
                    params[0] == Integer.TYPE &&
                    (params[1].isAssignableFrom(msgClass) || msgClass.isAssignableFrom(params[1])) &&
                    params[2] == List::class.java &&
                    params[3] == Bundle::class.java
            }
            if (legacyBind != null) {
                XposedBridge.hookMethod(
                    legacyBind,
                    BubbleBindCallback(fromUiState = false, msgClass = msgClass)
                )
                log("bubble hook: legacy bind(int, AIOMsgItem, List, Bundle)")
                return true
            }

            log("bubble hook: neither handleUIState nor legacy bind was found")
            false
        } catch (t: Throwable) {
            log("bubble hook failed: ${describe(t)}")
            false
        }
    }

    private inner class BubbleBindCallback(
        private val fromUiState: Boolean,
        private val msgClass: Class<*>
    ) : XC_MethodHook() {

        override fun beforeHookedMethod(param: MethodHookParam) {
            var binding = PerMessageEditRuntime.EMPTY_BINDING
            try {
                if (PerMessageEditRuntime.isHookActive()) {
                    val rootView = hostViewOf(param.thisObject)
                    val msgItem = if (fromUiState) {
                        extractMsgItemFromUiState(param.args.getOrNull(0), msgClass)
                    } else {
                        param.args.getOrNull(1)
                    }
                    val data = QqReflection.describeEditableMessage(msgItem)
                    if (data != null) {
                        val context = rootView?.context ?: currentActivity?.get()
                        val overrideText = if (context != null) {
                            MessageOverrideStore.get(context, data.msgKey)
                        } else {
                            null
                        }
                        binding = PerMessageEditRuntime.Binding(
                            msgKey = data.msgKey,
                            originalText = data.originalText,
                            overrideText = overrideText,
                            rootView = rootView
                        )
                    }
                }
            } catch (_: Throwable) {
                binding = PerMessageEditRuntime.EMPTY_BINDING
            }
            PerMessageEditRuntime.pushBinding(binding)
        }

        override fun afterHookedMethod(param: MethodHookParam) {
            val binding = PerMessageEditRuntime.popBinding() ?: return
            if (binding.msgKey.isEmpty()) return
            try {
                val rootView = binding.rootView ?: hostViewOf(param.thisObject) ?: return
                rememberBubbleView(binding.msgKey, rootView)
                val overrideText = binding.overrideText ?: return
                val target = findLastTextView(rootView, setOf(binding.originalText)) ?: return
                if (target.text?.toString() == binding.originalText) {
                    setTextDirect(target, overrideText)
                }
            } catch (_: Throwable) {
                // UI 侧异常不应影响 QQ 正常绑定消息
            }
        }
    }

    private fun extractMsgItemFromUiState(uiState: Any?, msgClass: Class<*>): Any? {
        if (uiState == null) return null
        val direct = QqReflection.invokeNoArg(uiState, "b")
        if (direct != null && msgClass.isInstance(direct)) return direct

        var current: Class<*>? = uiState.javaClass
        while (current != null && current != Any::class.java) {
            for (method in current.declaredMethods) {
                if (method.parameterTypes.isEmpty() && msgClass.isAssignableFrom(method.returnType)) {
                    try {
                        method.isAccessible = true
                        val result = method.invoke(uiState)
                        if (result != null && msgClass.isInstance(result)) return result
                    } catch (_: Throwable) {
                        // try next method
                    }
                }
            }
            current = current.superclass
        }
        return null
    }

    private fun hostViewOf(viewBinder: Any?): View? {
        if (viewBinder == null) return null
        val direct = QqReflection.invokeNoArg(viewBinder, "getHostView")
        if (direct is View) return direct

        var current: Class<*>? = viewBinder.javaClass
        while (current != null && current != Any::class.java) {
            for (field in current.declaredFields) {
                if (View::class.java.isAssignableFrom(field.type) && !Modifier.isStatic(field.modifiers)) {
                    try {
                        field.isAccessible = true
                        val value = field.get(viewBinder)
                        if (value is View) return value
                    } catch (_: Throwable) {
                        // try next field
                    }
                }
            }
            current = current.superclass
        }
        return null
    }

    // ---------------------------------------------------------------------------------------------
    // Menu injection
    // ---------------------------------------------------------------------------------------------

    private fun installMenuLayoutHook(): Boolean {
        return try {
            val layoutClass = XposedHelpers.findClass(MENU_LAYOUT_CLASS, classLoader)
            val setMenu = layoutClass.declaredMethods.firstOrNull { method ->
                method.name == "setMenu" &&
                    method.parameterTypes.size == 2 &&
                    View::class.java.isAssignableFrom(method.parameterTypes[1])
            }
            if (setMenu == null) {
                log("menu layout: setMenu(c, View) not found in $MENU_LAYOUT_CLASS")
                return false
            }

            XposedBridge.hookMethod(setMenu, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    try {
                        if (!PerMessageEditRuntime.isHookActive()) return
                        val layout = param.thisObject as? View ?: return
                        val menuObject = param.args.getOrNull(0) ?: return
                        val sourceView = param.args.getOrNull(1) as? View
                        val items = findMenuItemList(menuObject) ?: return
                        if (injectIntoItems(items, layout.context, sourceView)) {
                            if (!loggedMenuLayoutInjected) {
                                loggedMenuLayoutInjected = true
                                log("menu item '修改这条' injected via QQCustomMenuExpandableLayout.setMenu")
                            }
                        }
                    } catch (t: Throwable) {
                        logMenuFailureOnce("menu layout inject failed: ${describe(t)}")
                    }
                }
            })
            true
        } catch (t: Throwable) {
            log("menu layout hook failed: ${describe(t)}")
            false
        }
    }

    /**
     * 备用路径（旧版/结构变化时）：BaseContentComponent 子类返回长按菜单列表的方法。
     * 仅在主路径 setMenu Hook 不可用时安装；仅对 AIOTextContentComponent 生效。
     */
    private fun installMenuComponentHook(): Boolean {
        return try {
            val baseComponent = XposedHelpers.findClass(BASE_COMPONENT_CLASS, classLoader)
            val msgClass = XposedHelpers.findClass(AIO_MSG_CLASS, classLoader)

            val getMsg = baseComponent.declaredMethods.firstOrNull { method ->
                method.returnType == msgClass && method.parameterTypes.isEmpty()
            }
            val listMethodName = baseComponent.declaredMethods.firstOrNull { method ->
                Modifier.isAbstract(method.modifiers) &&
                    List::class.java.isAssignableFrom(method.returnType) &&
                    method.parameterTypes.isEmpty()
            }?.name
            if (getMsg == null || listMethodName == null) {
                log("menu component fallback: BaseContentComponent menu method not found")
                return false
            }

            val hookedClasses = ConcurrentHashMap.newKeySet<Class<*>>()
            XposedBridge.hookAllConstructors(baseComponent, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    try {
                        val componentClass = param.thisObject.javaClass
                        if (componentClass == baseComponent) return
                        if (!isTextComponent(componentClass.name)) return
                        if (!hookedClasses.add(componentClass)) return

                        val listMethod = try {
                            componentClass.getMethod(listMethodName)
                        } catch (_: NoSuchMethodException) {
                            componentClass.getDeclaredMethod(listMethodName).also { it.isAccessible = true }
                        }

                        XposedBridge.hookMethod(listMethod, object : XC_MethodHook() {
                            override fun afterHookedMethod(hookParam: MethodHookParam) {
                                try {
                                    if (!PerMessageEditRuntime.isHookActive()) return
                                    val result = hookParam.result as? List<*> ?: return
                                    if (result.any { MenuHelperLoader.isOurItem(it) }) return
                                    if (result.isEmpty()) return

                                    val msgItem = getMsg.invoke(hookParam.thisObject) ?: return
                                    val data = QqReflection.describeEditableMessage(msgItem) ?: return
                                    val iconResId = findUsableIconResId(result)
                                    val context = currentActivity?.get()
                                    val action = Runnable { handleEditClick(context, null, data) }
                                    val item = MenuHelperLoader.createMenuItem(
                                        classLoader,
                                        msgItem,
                                        iconResId,
                                        action
                                    ) ?: return
                                    hookParam.result = listOf(item) + result
                                    if (!loggedMenuComponentInjected) {
                                        loggedMenuComponentInjected = true
                                        log("menu item '修改这条' injected via BaseContentComponent fallback")
                                    }
                                } catch (t: Throwable) {
                                    logMenuFailureOnce("menu component inject failed: ${describe(t)}")
                                }
                            }
                        })
                    } catch (t: Throwable) {
                        log("menu component class hook failed: ${describe(t)}")
                    }
                }
            })
            log("menu component fallback hook installed (BaseContentComponent constructors)")
            true
        } catch (t: Throwable) {
            log("menu component hook failed: ${describe(t)}")
            false
        }
    }

    private fun isTextComponent(className: String): Boolean {
        return className == TEXT_COMPONENT_CLASS || className.endsWith("TextContentComponent")
    }

    @Suppress("UNCHECKED_CAST")
    private fun findMenuItemList(menuObject: Any): MutableList<Any?>? {
        var fallback: MutableList<Any?>? = null
        var current: Class<*>? = menuObject.javaClass
        while (current != null && current != Any::class.java) {
            for (field in current.declaredFields) {
                if (Modifier.isStatic(field.modifiers)) continue
                if (!List::class.java.isAssignableFrom(field.type)) continue
                try {
                    field.isAccessible = true
                    val list = field.get(menuObject) as? MutableList<Any?> ?: continue
                    if (list.isEmpty()) {
                        if (fallback == null) fallback = list
                        continue
                    }
                    if (list.any { isMenuItemCandidate(it) }) return list
                    if (fallback == null) fallback = list
                } catch (_: Throwable) {
                    // try next field
                }
            }
            current = current.superclass
        }
        return fallback
    }

    private fun isMenuItemCandidate(item: Any?): Boolean {
        if (item == null) return false
        if (MenuHelperLoader.isOurItem(item)) return true
        var current: Class<*>? = item.javaClass
        while (current != null && current != Any::class.java) {
            if (current.name == MENU_ITEM_BASE_CLASS) return true
            current = current.superclass
        }
        return QqReflection.invokeNoArg(item, "d") != null
    }

    /** 复用菜单里已有的合法图标资源，避免使用跨版本会变化的硬编码资源 ID。 */
    private fun findUsableIconResId(items: List<*>): Int {
        for (item in items) {
            val icon = (QqReflection.invokeNoArg(item, "b") as? Number)?.toInt() ?: 0
            if (icon != 0) return icon
        }
        return 0
    }

    private fun extractMsgItemFromMenuItem(item: Any?): Any? {
        if (item == null) return null
        val direct = QqReflection.invokeNoArg(item, "d")
        if (direct != null && direct.javaClass.name.contains("AIOMsgItem")) return direct

        var current: Class<*>? = item.javaClass
        while (current != null && current != Any::class.java) {
            for (method in current.declaredMethods) {
                if (method.parameterTypes.isEmpty() && method.returnType.name.contains("AIOMsgItem")) {
                    try {
                        method.isAccessible = true
                        val result = method.invoke(item)
                        if (result != null) return result
                    } catch (_: Throwable) {
                        // try next method
                    }
                }
            }
            current = current.superclass
        }
        return null
    }

    /**
     * 往菜单列表里插入「修改这条」。只对纯文本消息生效（非文本消息 describeEditableMessage 返回 null）。
     */
    private fun injectIntoItems(items: MutableList<Any?>, hostContext: Context?, sourceView: View?): Boolean {
        if (items.any { MenuHelperLoader.isOurItem(it) }) return false
        val firstItem = items.firstOrNull() ?: return false
        val msgItem = extractMsgItemFromMenuItem(firstItem) ?: return false
        val data = QqReflection.describeEditableMessage(msgItem) ?: return false
        val iconResId = findUsableIconResId(items)
        val context = sourceView?.context ?: hostContext ?: currentActivity?.get()

        val action = Runnable { handleEditClick(context, sourceView, data) }
        val item = MenuHelperLoader.createMenuItem(classLoader, msgItem, iconResId, action) ?: return false

        return try {
            items.add(0, item)
            true
        } catch (t: Throwable) {
            try {
                items.add(item)
                true
            } catch (t2: Throwable) {
                logMenuFailureOnce("unable to add menu item: ${describe(t2)}")
                false
            }
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Edit dialog
    // ---------------------------------------------------------------------------------------------

    private fun handleEditClick(
        capturedContext: Context?,
        sourceView: View?,
        data: QqReflection.EditableMessage
    ) {
        try {
            if (!PerMessageEditRuntime.isHookActive()) return
            val baseContext = capturedContext ?: sourceView?.context ?: currentActivity?.get() ?: return
            val activity = findActivity(baseContext) ?: currentActivity?.get() ?: return
            if (activity.isFinishing || activity.isDestroyed) return
            val appContext = activity.applicationContext ?: activity
            val currentOverride = MessageOverrideStore.get(appContext, data.msgKey)
            showEditDialog(activity, appContext, sourceView, data, currentOverride)
        } catch (t: Throwable) {
            log("open edit dialog failed: ${describe(t)}")
        }
    }

    private fun showEditDialog(
        activity: Activity,
        appContext: Context,
        sourceView: View?,
        data: QqReflection.EditableMessage,
        currentOverride: String?
    ) {
        val density = activity.resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density + 0.5f).toInt()

        val container = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(8), dp(22), dp(4))
        }
        val tip = TextView(activity).apply {
            text = "仅修改本机界面显示，不会改动聊天记录，也不会影响对方看到的内容。"
            textSize = 13f
            setTextColor(0xFF6B7280.toInt())
            setLineSpacing(0f, 1.15f)
        }
        val input = EditText(activity).apply {
            setText(currentOverride ?: data.originalText)
            setSelection(text?.length ?: 0)
            hint = "输入要替换显示的文本"
            inputType = InputType.TYPE_CLASS_TEXT or
                InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            minLines = 3
            maxLines = 8
            gravity = Gravity.TOP or Gravity.START
            textSize = 15f
            setPadding(dp(8), dp(10), dp(8), dp(10))
        }
        container.addView(tip)
        container.addView(
            input,
            LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(10) }
        )

        val dialog = AlertDialog.Builder(activity)
            .setTitle("修改这条消息")
            .setView(container)
            .setPositiveButton("保存", null)
            .setNegativeButton("取消", null)
            .setNeutralButton("恢复原样", null)
            .create()

        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val newText = input.text?.toString().orEmpty()
                when {
                    newText.isBlank() -> {
                        Toast.makeText(
                            activity,
                            "内容不能为空；如需恢复原样请点「恢复原样」",
                            Toast.LENGTH_SHORT
                        ).show()
                    }

                    newText == data.originalText -> {
                        clearOverride(activity, appContext, sourceView, data, currentOverride, dialog)
                    }

                    else -> {
                        saveOverride(
                            activity, appContext, sourceView, data, currentOverride, newText, dialog
                        )
                    }
                }
            }
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                clearOverride(activity, appContext, sourceView, data, currentOverride, dialog)
            }
        }

        dialog.show()
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        input.requestFocus()
    }

    private fun saveOverride(
        activity: Activity,
        appContext: Context,
        sourceView: View?,
        data: QqReflection.EditableMessage,
        previousOverride: String?,
        newText: String,
        dialog: AlertDialog
    ) {
        if (!MessageOverrideStore.put(appContext, data.msgKey, newText)) {
            Toast.makeText(activity, "保存失败：无法写入本地覆盖记录", Toast.LENGTH_SHORT).show()
            return
        }

        val target = findTargetTextView(sourceView, data.msgKey, data.originalText, previousOverride)
        val updated = target != null && setTextDirect(target, newText)
        val message = if (updated) {
            "已修改本条消息（仅本机显示）"
        } else {
            "已保存，本条消息刷新或重新进入会话后生效"
        }
        Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
        dialog.dismiss()
    }

    private fun clearOverride(
        activity: Activity,
        appContext: Context,
        sourceView: View?,
        data: QqReflection.EditableMessage,
        previousOverride: String?,
        dialog: AlertDialog
    ) {
        if (previousOverride == null) {
            Toast.makeText(
                activity,
                "这条消息没有逐条修改；当前显示来自原文或全局规则",
                Toast.LENGTH_SHORT
            ).show()
            dialog.dismiss()
            return
        }
        if (!MessageOverrideStore.remove(appContext, data.msgKey)) {
            Toast.makeText(activity, "恢复失败：无法写入本地覆盖记录", Toast.LENGTH_SHORT).show()
            return
        }

        // 清除逐条覆盖后，应显示全局规则的结果（若有），与下次气泡绑定的表现保持一致。
        val restoredText = PerMessageEditRuntime.globalTransform?.invoke(data.originalText) ?: data.originalText
        val target = findTargetTextView(sourceView, data.msgKey, data.originalText, previousOverride)
        val updated = target != null && setTextDirect(target, restoredText)
        Toast.makeText(
            activity,
            if (updated) "已恢复原样" else "已清除本条修改，重新进入会话后恢复",
            Toast.LENGTH_SHORT
        ).show()
        dialog.dismiss()
    }

    private fun findTargetTextView(
        sourceView: View?,
        msgKey: String,
        originalText: String,
        currentOverride: String?
    ): TextView? {
        val candidates = LinkedHashSet<String>()
        candidates.add(originalText)
        if (!currentOverride.isNullOrEmpty()) candidates.add(currentOverride)
        PerMessageEditRuntime.globalTransform?.invoke(originalText)?.let { candidates.add(it) }

        // 首选气泡根视图（只包含一条消息），避免在多条相同文本的消息中改错。
        getBubbleView(msgKey)?.let { root ->
            findLastTextView(root, candidates)?.let { return it }
        }

        // 其次从长按菜单的锚点视图向上找，但不越过列表/滚动容器。
        var view: View? = sourceView
        var depth = 0
        while (view != null && depth < 5) {
            if (isScrollContainer(view)) break
            findLastTextView(view, candidates)?.let { return it }
            view = view.parent as? View
            depth++
        }
        return null
    }

    private fun findLastTextView(root: View, candidates: Set<String>): TextView? {
        if (candidates.isEmpty()) return null
        val matches = ArrayList<TextView>()
        collectMatchingTextViews(root, candidates, matches)
        // 同一气泡里通常昵称在上、正文在下；出现同名碰撞时取最后一个匹配项（正文）。
        return matches.lastOrNull()
    }

    private fun collectMatchingTextViews(
        view: View,
        candidates: Set<String>,
        out: MutableList<TextView>
    ) {
        if (view is TextView) {
            val text = view.text?.toString()
            if (text != null && text in candidates) {
                out.add(view)
            }
        }
        if (view is ViewGroup) {
            for (index in 0 until view.childCount) {
                collectMatchingTextViews(view.getChildAt(index), candidates, out)
            }
        }
    }

    private fun isScrollContainer(view: View): Boolean {
        val name = view.javaClass.name
        return name.contains("RecyclerView") ||
            name.contains("ListView") ||
            name.contains("ScrollView") ||
            name.contains("ViewPager")
    }

    private fun setTextDirect(view: TextView, text: String): Boolean {
        val previousBypass = PerMessageEditRuntime.isBypassed()
        PerMessageEditRuntime.setBypassed(true)
        return try {
            view.text = text
            true
        } catch (_: Throwable) {
            false
        } finally {
            PerMessageEditRuntime.setBypassed(previousBypass)
        }
    }

    private fun findActivity(context: Context?): Activity? {
        var current = context
        var depth = 0
        while (current is ContextWrapper && depth < 10) {
            if (current is Activity) return current
            current = current.baseContext
            depth++
        }
        return current as? Activity
    }

    @Synchronized
    private fun rememberBubbleView(msgKey: String, view: View) {
        bubbleViews[msgKey] = WeakReference(view)
    }

    @Synchronized
    private fun getBubbleView(msgKey: String): View? = bubbleViews[msgKey]?.get()

    @Synchronized
    private fun logMenuFailureOnce(message: String) {
        if (loggedMenuInjectFailure) return
        loggedMenuInjectFailure = true
        log(message)
    }

    private fun describe(t: Throwable): String = "${t.javaClass.simpleName}: ${t.message}"

    private fun log(message: String) {
        try {
            XposedBridge.log("$TAG: $message")
        } catch (_: Throwable) {
            // ignore logging failures
        }
    }

    companion object {
        private const val TAG = "QQTextReplacer"
        private const val VIEW_BINDER_CLASS = "com.tencent.mobileqq.aio.msglist.holder.AIOBubbleMsgItemVB"
        private const val AIO_MSG_CLASS = "com.tencent.mobileqq.aio.msg.AIOMsgItem"
        private const val MENU_ITEM_BASE_CLASS = "com.tencent.qqnt.aio.menu.ui.f"
        private const val MENU_LAYOUT_CLASS = "com.tencent.qqnt.aio.menu.ui.QQCustomMenuExpandableLayout"
        private const val BASE_COMPONENT_CLASS = "com.tencent.mobileqq.aio.msglist.holder.component.BaseContentComponent"
        private const val TEXT_COMPONENT_CLASS = "com.tencent.mobileqq.aio.msglist.holder.component.text.AIOTextContentComponent"
        private const val MAX_BUBBLE_VIEWS = 64
    }
}
