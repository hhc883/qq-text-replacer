# QQ 文本替换（qq-text-replacer）

一个 Android **LSPosed / Xposed 模块**，在 QQ（`com.tencent.mobileqq`）主进程中做两类**仅本机界面显示**的文本替换：

1. **全局规则替换（v1.0.0）**：在配置页维护 `原文=>替换文本` 规则，命中 `TextView` 时自动替换。
2. **长按修改单条消息（v1.1.0 新增）**：在 QQ 聊天界面长按一条文本消息，菜单里多出「修改这条」，输入新文本后**只替换这一条消息**的显示；之后可随时在弹窗里「恢复原样」。

两者都不修改 QQ 数据库、聊天记录、网络请求或发送内容，也不涉及 NTQQ 内部混淆类。

- **GitHub 仓库**：<https://github.com/hhc883/qq-text-replacer>
- **下载 APK**：[Releases · v1.1.0](https://github.com/hhc883/qq-text-replacer/releases/tag/v1.1.0)（`qq-text-replacer-v1.1.0-debug.apk`）

## 目录与文件

```text
qq-text-replacer/
├── settings.gradle.kts / build.gradle.kts
├── gradlew / gradlew.bat / gradle/          # Gradle 8.7 Wrapper
├── lint.xml
├── tools/menu-helper/                       # 「修改这条」菜单项 helper dex 的源码与生成脚本
│   ├── build_helper.py                      # 生成内嵌 Base64 dex -> MenuHelperDexData.kt
│   ├── stubs/                               # 仅编译期使用的 QQ 菜单项基类 stub（不进 APK）
│   └── src/.../EditableMessageMenuItem.java
└── app/
    ├── build.gradle.kts                     # compileSdk/targetSdk 34，minSdk 26，versionName 1.1.0
    ├── proguard-rules.pro
    └── src/
        ├── main/
        │   ├── AndroidManifest.xml          # xposedmodule / xposeddescription / xposedminversion=93 / xposedsharedprefs
        │   ├── assets/xposed_init           # com.example.qqtextreplacer.MainHook
        │   ├── java/com/example/qqtextreplacer/
        │   │   ├── MainHook.kt              # 入口；TextView 全局 Hook；逐条修改的启动
        │   │   ├── RuleManager.kt           # 全局规则解析/替换、SharedPreferences 读写
        │   │   ├── MainActivity.kt          # 单页配置界面
        │   │   ├── PerMessageEditHook.kt    # 长按菜单注入 + 气泡绑定 + 编辑弹窗
        │   │   ├── PerMessageEditRuntime.kt # 绑定栈、逐条覆盖与全局规则的协调
        │   │   ├── MessageOverrideStore.kt  # 逐条覆盖 JSON 持久化（QQ 私有目录）
        │   │   ├── QqReflection.kt          # 反射解析 AIOMsgItem / MsgRecord 纯文本
        │   │   ├── MenuHelperLoader.kt      # 运行时加载内嵌 helper dex 并创建菜单项
        │   │   └── MenuHelperDexData.kt     # 由 build_helper.py 生成的 Base64 helper dex
        │   └── res/                         # 单页布局、主题、颜色、图标等
        └── test/java/...                    # 24 个 JVM 单元测试
```

## 全局规则说明

- `SharedPreferences` 文件：`replace_rules`。
- 键：`enabled`（总开关，默认 `true`）、`match_mode`（`exact` / `contains`，默认 `exact`）、`rules_raw`（规则文本）、`per_message_enabled`（长按修改开关，默认 `true`）。
- 每行一条规则：`原文=>替换后的文本`。
  - 以**第一个** `=>` 分隔；原文和替换文本去掉首尾空白；替换文本允许为空（表示删除命中文本）。
  - 空行、`#` 开头的注释行被忽略；缺少 `=>` 或原文为空的行非法，界面会提示行号。
  - 原文重复时后一条覆盖前一条；有效条数按去重后的数量计。
- 匹配模式：
  - **精确模式（默认）**：整段文本与原文完全相等才替换。
  - **包含模式**：按书写顺序把文本里的原文全部替换；后一条规则会作用于前一条结果，容易误伤界面文字。
- 一条有效规则都没有时（包括只写注释、全部写错），QQ 中使用兜底测试规则 `测试123 => 替换成功`，界面会明确提示。

## 长按修改单条消息（v1.1.0）

### 使用方式

1. 确保配置页的「启用文本替换」和「启用长按『修改这条』」都打开并已保存，QQ 已重启。
2. 在 QQ 聊天界面**长按一条纯文本消息**，在原有长按菜单中点击「修改这条」。
3. 弹窗会以该消息原始文本预填输入框；改成新内容后点「保存」。
   - 当前气泡立即刷新为新文本；退出重进、滚动复用、重启 QQ 后仍保持。
   - 点「恢复原样」会删除这条覆盖；如果这条消息同时命中全局规则，会恢复为全局规则的结果。
   - 输入与原文完全相同视为恢复原样；输入空白会被拒绝并提示。
4. 逐条覆盖**优先于全局规则**：一条消息一旦有逐条覆盖，绑定气泡时不再套用全局规则；清除逐条覆盖后全局规则重新生效。

### 生效范围与存储

- 仅支持**纯文本消息**（`MsgRecord.elements` 全部由 `textElement` 组成）。图片、语音、视频、文件、卡片、回复、引用、合并转发、系统表情等消息不会出现「修改这条」。
- 逐条覆盖记录保存在 QQ 自己的应用私有目录：
  `filesDir/qq_text_replacer_overrides.json`
  格式为 `{"chatType:peerUid:msgId": "新的显示文本"}`，与 QQ 数据库、聊天记录文件完全独立；卸载 QQ 或清除 QQ 数据时会一并清除。
- 弹窗和气泡刷新只改 `TextView` 的显示文本；QQ 实际保存、转发、引用、发送的仍是原始消息数据。已覆盖的消息同时不会套用全局规则。
- 仅改当前气泡中与原文匹配的 `TextView`（同一气泡出现昵称与正文同名时取遍历顺序靠后的正文 TextView）；如果界面刷新时机与 QQ 版本不同导致当次未刷新，覆盖已落盘，重新进入会话后会生效。

### 版本兼容与降级

当前实现基于公开的 Android QQNT 结构（QQNT-Patcher 标注支持 9.2.90–9.3.85，QAuxiliary / GalQQ 同类 Hook 也使用相同类名）：

| 用途 | 类 / 方法 |
| --- | --- |
| 长按菜单容器 | `com.tencent.qqnt.aio.menu.ui.QQCustomMenuExpandableLayout.setMenu(c, View)` |
| 菜单项基类 | `com.tencent.qqnt.aio.menu.ui.f`（`b()` 图标、`c()` id、`d()` 消息、`e()` 类型、`f()` 标题、`h()` 点击） |
| 消息对象 | `com.tencent.mobileqq.aio.msg.AIOMsgItem.getMsgRecord()` |
| 气泡绑定（主路径） | `com.tencent.mobileqq.aio.msglist.holder.AIOBubbleMsgItemVB.handleUIState(uiState)`，`uiState.b()` 取消息 |
| 气泡绑定（旧版回退） | `AIOBubbleMsgItemVB` 的 `(int, AIOMsgItem, List, Bundle)` 方法 |
| 菜单列表（备用回退） | `BaseContentComponent` 子类 `AIOTextContentComponent` 的抽象菜单列表方法（仅在主路径不可用时启用） |

- 菜单项子类 `EditableMessageMenuItem extends com.tencent.qqnt.aio.menu.ui.f` 被编译成约 1.3 KB 的独立 dex，内嵌于 `MenuHelperDexData`；运行时用 **QQ 的 ClassLoader 作为父加载器**的 `InMemoryDexClassLoader` 加载，链接 QQ 真实的菜单项基类。helper dex 不包含任何 stub 定义，也不引用模块自身类（只通过 `Runnable` 回调）。
- **如果 QQ 版本结构变化**（基类改名、方法签名变化等），helper 加载会抛异常并被捕获：LSPosed 日志出现 `QQTextReplacer: menu helper unavailable on this QQ version: ...` 或 `per-message hooks: ... false`，此时长按菜单不会多出「修改这条」，但**全局规则替换完全不受影响**，也不会让 QQ 崩溃。
- **本环境没有真机 / LSPosed / 真实 QQ**，所以长按修改功能的运行时行为（菜单项是否成功插入、点击弹窗、气泡刷新）**尚未实机验证**，只完成了编译、JVM 单元测试、Lint 与 APK/helper dex 静态校验。如果你的 QQ 版本没有出现「修改这条」，把 QQ 版本号和 LSPosed 日志里 `QQTextReplacer` 开头的行发来即可继续适配。

## 构建

要求：JDK 17+（本机用 JDK 21 验证）、Android SDK Platform 34、Build-Tools 34.0.0。

1. 配置 SDK 路径（`local.properties` 或 `ANDROID_HOME`）：

   ```properties
   sdk.dir=C\:/path/to/Android/Sdk
   ```

2. 构建与检查：

   ```bash
   ./gradlew assembleDebug
   ./gradlew testDebugUnitTest lintDebug
   # Windows 也可用 gradlew.bat
   ```

   产物：`app/build/outputs/apk/debug/app-debug.apk`。

3. 如果修改了 `tools/menu-helper/` 下的 helper 或 QQ 菜单项 stub，重新生成内嵌 dex：

   ```bash
   python tools/menu-helper/build_helper.py --sdk C:/path/to/Android/Sdk
   ```

首次构建需要从 Google Maven / Maven Central / `https://api.xposed.info/` 下载依赖。`de.robv.android.xposed:api:82` 为 `compileOnly`，不会打进 APK；helper 的 stub 仅参与 `javac`，不会进 helper dex，更不会进 APK。

## 安装与使用

1. 安装 [v1.1.0 Release APK](https://github.com/hhc883/qq-text-replacer/releases/download/v1.1.0/qq-text-replacer-v1.1.0-debug.apk)（或本地 `dist/qq-text-replacer-v1.1.0-debug.apk` / 自行构建的 `app-debug.apk`；覆盖安装旧版即可，包名相同，配置和逐条覆盖记录保留）。
2. LSPosed 管理器 → 模块 → 启用「QQ 文本替换」→ 作用域勾选 **QQ（com.tencent.mobileqq）**。
3. **先强行停止「QQ 文本替换」这个模块应用，再重新打开它**，让 LSPosed 接管共享配置目录；否则保存会回退私有目录并给出黄色提示，QQ 读不到。
4. 在配置页确认总开关、逐条修改开关和规则，点击「保存规则」；正常保存提示 `已保存，请强行停止 QQ 后生效`。
5. 强行停止 QQ 并重新打开。规则和开关只在 QQ 进程启动时读取一次，**改配置后必须重启 QQ**。
6. 验证：
   - 全局规则：没有有效规则时，整段 `测试123` 会显示为 `替换成功`；有自定义规则时用自定义原文验证。
   - 逐条修改：在聊天中长按一条文本消息 → 点「修改这条」→ 改成新内容保存 → 当前气泡立即变化，重启 QQ 后仍保持；再次长按可「恢复原样」。

## 验收结果（v1.1.0）

| 项目 | 结果 |
| --- | --- |
| `./gradlew testDebugUnitTest assembleDebug lintDebug` | `BUILD SUCCESSFUL`，Kotlin 编译零警告 |
| 单元测试 | 4 个测试类共 24 个测试全部通过（0 失败 / 0 跳过） |
| Android Lint | `No issues found.`（0 error / 0 warning） |
| APK 包名 / 版本 | `com.example.qqtextreplacer`，`versionCode 2`，`versionName 1.1.0` |
| SDK | `minSdk 26`、`targetSdk 34`、`compileSdk 34` |
| 签名 | APK Signature Scheme v2 校验通过（Android Debug 证书） |
| `assets/xposed_init` | 仅一行 `com.example.qqtextreplacer.MainHook` |
| Xposed API 打包检查 | DEX 中定义 `de.robv.android.xposed` 类数量为 **0** |
| helper dex | 1,324 字节，仅定义 `EditableMessageMenuItem`，父类为 `com.tencent.qqnt.aio.menu.ui.f`；主 DEX 中不包含该类（仅作 Base64 数据内嵌） |
| 权限 | 未声明网络等额外权限（仅 AndroidX 自动生成的应用内动态接收器权限） |

交付 APK：`dist/qq-text-replacer-v1.1.0-debug.apk`（3,280,485 字节）

```text
SHA-256: 25aa373a672780f892752b6bd59a5858f646b718751cae592f15b269e1febead
```

单元测试覆盖：规则解析/精确与包含替换/空替换/正则字符按字面处理（12）、逐条覆盖与全局规则协调的线程内状态机（5）、从 `AIOMsgItem/MsgRecord` 提取纯文本与消息键（5）、内嵌 helper dex 的格式与关键引用（2）。

### 验证边界

没有 Android 真机、模拟器或 LSPosed 运行环境，因此**未在真实 QQ 中安装运行**。已完成的验证是：编译、24 个 JVM 单元测试、Lint、APK 结构/签名/权限/元数据、DEX 类清单、helper dex 反汇编（`dexdump`）与 `AIOMsgItem` 反射解析逻辑。尤其是长按菜单注入依赖 QQ 真实内部结构，**必须在目标 QQ 版本上实测确认**。

## 已知边界与注意事项

- **仅覆盖 `TextView` 系控件**：由 `TextView` 及其子类绘制的文本可被替换/刷新；自定义绘制、WebView、Compose、直接 `StaticLayout` 绘制的页面不会命中。
- **逐条修改仅限纯文本消息**：带系统表情/图片/回复/卡片等元素的消息不会出现「修改这条」；系统表情若拆成独立元素也会被跳过。QQ 版本升级后 AIO 组件结构变化可能导致该功能自动降级关闭。
- **包含模式容易误伤**：如 `1=>2` 会改掉所有含 `1` 的文本（包括未读数、时间）；推荐精确模式。
- **仅支持 LSPosed 的共享配置机制**：依赖 New XSharedPreferences（`xposedsharedprefs`）。原版 Xposed / EdXposed 对 Android 7+ 的 `MODE_WORLD_READABLE` 支持不同，不在保证范围内。
- **规则文件可被其他应用读取**：LSPosed 会把 `replace_rules` 重定向到共享目录，规则内容不要放密码等敏感信息。逐条覆盖文件位于 QQ 私有目录，不对外共享。
- **Debug 签名**：当前为 debug 签名 APK，适合个人设备测试；长期分发请自行配置 release 签名。
- **只替换本地显示**：截图或屏幕上看到的文字会变化，但 QQ 实际保存、发送、转发、引用的是原始数据；本模块不提供也不应被用于伪造聊天记录等用途。
