# BurnInMask · 烧屏遮罩

> 按「应用 × 内屏/外屏 × 屏幕方向」独立记忆的可调节遮挡条：只在目标 App 前台出现，退出立即消失。
> 零第三方依赖、默认无需 root（可选 Root 模式）、无需悬浮窗权限、无轮询无定时器，release APK 约 54 KB。

OLED 屏幕上长期固定显示的区域（状态栏、导航栏、短视频的按钮栏、直播挂件、游戏 HUD 等）最容易留下残影。本工具用一条或多条可自由拖动、缩放、调色、调透明度的深色矩形盖住这些区域，降低该区域的发光负载；同时**只在你指定的应用里出现**，不会污染桌面和其他应用。

基于三星 Trifold（SM-F9680）开发，其他机型自测。

---

## 特性

- **按应用生效**：先在应用列表里勾选要监控的应用（支持按应用名 / 包名搜索），遮罩只在这些应用处于前台时显示，切走立即隐藏。
- **每个应用一套独立配置**：主界面的「已设置应用」栏会列出所有已勾选应用，标注 `✓ 已配置` / `＋ 未配置` / `← 当前`；点抖音就是抖音的配置，点快手就是快手的全新配置，互不覆盖。可单独「清空当前应用配置」。
- **内屏 / 外屏、横屏 / 竖屏独立记忆**：布局按 `layout_<包名>_<inner|outer>_<port|land>` 四个槽位分别持久化，实时检测当前屏幕与方向并自动加载对应一套；折叠屏合上/展开、自动旋转下都不会互相串。新屏幕首次进入且无配置时，按两屏尺寸比例从另一块屏的布局缩放出起点，再单独微调保存。
- **关于页面**：主界面底部「关于烧屏遮罩」显示版本、发布包名、构建时间（编译期写入）与开发者。
- **可视化编辑**：拖动遮挡条主体移动，拖四角手柄缩放；4 种颜色预设 + 0~255 不透明度；可增删多条遮挡条。
- **无需 root / 悬浮窗权限**：基于 `AccessibilityService` + `TYPE_ACCESSIBILITY_OVERLAY`，只申请无障碍服务开关。
- **普通 / Root 双模式可选**：普通模式完全免 root，强停后引导去设置里重开；Root 模式在打开 App 时用 `su` 自动重连无障碍服务，无需手动进设置。
- **分屏 / 多窗口兼容**：分屏、自由窗口下另一半应用或浮窗的窗口事件不会让遮罩消失；以「目标 App 窗口是否仍在屏幕上」判定是否离开，而非靠类名猜。
- **极致省电**：无 Handler 定时器、无轮询；只在疑似离开或目标 App 事件前台核对时按需查询一次窗口列表并做时间戳节流，配置内存缓存，非目标应用时彻底移除 overlay 窗口（零合成层）。
- **极小体积**：Kotlin + 原生 View，无 AndroidX、无 kotlin-stdlib 显式依赖、无第三方库；R8 代码压缩 + 资源压缩后 release APK 约 54 KB。

---

## 工作原理

```
系统窗口状态事件 (TYPE_WINDOW_STATE_CHANGED)
        │
        ▼
MaskAccessibilityService  ── 内存缓存 targets / enabled / editing
        │  过滤自身包名；高频系统临时层事件节流（字符串判断）
        ├── 目标 App 窗口事件 → 按 (包名, 内外屏, 方向) 读取布局 → WindowManager.addView(TYPE_ACCESSIBILITY_OVERLAY)
        ├── 非目标窗口事件但目标窗口仍在屏幕上（分屏 / 浮窗 / 音量面板）→ 忽略，保持遮罩
        └── 目标窗口已不在屏幕上 → 立即 removeView，并保存当前布局到对应槽位
                              ▲
                              │ SharedPreferences
        MainActivity / AppListActivity ── 编辑配置、拖动缩放实时写入槽位
```

关键点：

| 机制 | 实现 |
| --- | --- |
| 前台判定 | 只监听 `typeWindowStateChanged`，`notificationTimeout=300`；非目标窗口事件用 `getWindows()` 确认目标窗口是否仍在屏幕上；桌面事件（包名与类名均含 Launcher）直接判离开 |
| 多窗口 / 分屏 | `canRetrieveWindowContent=true` + `FLAG_RETRIEVE_INTERACTIVE_WINDOWS`（服务连接时动态设置）；仅在疑似离开/离开后补发事件时按需查询，高频系统层事件用 `lastWindowCheck` 节流 800ms，不订阅 `typeWindowsChanged` |
| 覆盖层类型 | `TYPE_ACCESSIBILITY_OVERLAY` + `FLAG_NOT_TOUCHABLE`（编辑态去掉该标志以便拖动） |
| 内外屏 / 方向判定 | `WindowManager` 一次读取实际显示宽高与密度（`Prefs.screenInfo()`），短边 ≥600dp 判内屏、否则外屏；宽 ≥ 高判横屏。配合 `onConfigurationChanged` 系统回调，不轮询 |
| 布局持久化 | `layout_<pkg>_<inner\|outer>_<port\|land>`，格式 `id,x,y,w,h,color\|...`；旧版 `_port`/`_land` 无损迁移到内屏槽位 |
| 跨屏起点 | 新槽位首次为空时，从另一块屏已保存布局按记录的两屏尺寸比例缩放；仅本地计算，零额外查询 |
| 编辑归属 | `edit_pkg`（用户显式点选）与 `active_pkg`（运行时前台归属）分离，避免切应用时串配置 |
| 离开后残留事件 | 不用盲时间抑制（会吞掉快速切回的真实进入事件）；按 `getWindows()` + 活动窗口根包名辨别目标窗口是否真在屏幕上，只有明确不在才忽略，非定时器、无轮询 |
| 服务恢复 | 普通模式三态检测 + 弹窗引导；Root 模式用 `su` 写回 `enabled_accessibility_services` 让系统重新绑定 |

---

## 运行模式

主界面顶部可随时切换，**默认普通模式**，选择记在 `mode` 键里，卸载/清除数据才重置。

| | 普通模式 | Root 模式 |
| --- | --- | --- |
| 是否需要 root | 否 | 是（需 `su` 且已授权，例如 KernelSU / Magisk） |
| 完全退出（强制停止、划掉最近任务）后 | 需到系统设置把「烧屏遮罩」关闭再重新打开，App 会三态检测并弹窗引导 | **不用手动重开**：打开一次本 App，自动把服务写回 secure settings，系统随即重新绑定 |
| 权限动作 | 只读 `Settings.Secure` | 打开设置页且服务未运行时，后台线程执行一次 `su -c "settings put secure ..."`，8 秒看门狗防卡死 |
| 对其他无障碍服务 | 无影响 | 读现有整串设置，**只追加/重绑本服务**，完整保留其他已启用服务 |

实现要点（`RootBridge.kt`）：

- 若开关里已有本服务，先移除再写回（toggle 才能触发系统重新绑定）；没有则直接追加。
- 命令参数只允许 `[A-Za-z0-9/._:-]`，用单引号包裹，杜绝 shell 注入。
- **省电约束不变**：只在用户打开设置页时执行一次，无常驻守护进程、无轮询、无 `Handler` 定时器；服务重连本身由系统完成。
- 未取得 root 授权或命令失败会给出明确 Toast，可切回普通模式手动开启。
- 边界：系统重新绑定服务时不会补发当前前台窗口事件，所以重连后需切到目标 App（产生一次窗口事件）遮罩才出现；正常路径「打开 App → 自动重连 → 进抖音」天然满足。

> 无 root 时选 Root 模式不会损坏任何东西，只是自动重连失败并提示；所有配置数据始终保留。

---

## 快速开始

### 环境要求

- JDK 17
- Android SDK（compileSdk 34），`local.properties` 中 `sdk.dir` 指向本机 SDK
- Gradle 8.9（由 `gradlew` wrapper 自动下载，无需单独安装）
- 设备 Android 7.0+（minSdk 24），已开启 USB 调试或无线调试

### 构建

```bash
# Windows
./gradlew.bat assembleRelease

# macOS / Linux
./gradlew assembleRelease
```

产物：`app/build/outputs/apk/release/app-release.apk`

> release 使用 `~/.android/debug.keystore` 签名，保证可直接安装、覆盖旧版不丢数据。
> **仅用于自用 / 测试**；若要正式分发，请换成正式签名配置。

### 安装

```bash
adb install -r app/build/outputs/apk/release/app-release.apk
```

无线调试（Android 11+）：

```bash
adb pair <设备IP>:<配对端口> <配对码>
adb connect <设备IP>:<调试端口>
adb install -r app/build/outputs/apk/release/app-release.apk
```

### 首次使用

1. 打开 App，在「运行模式」选择普通或 Root（默认普通）；点「开启无障碍服务」，在系统设置里打开「烧屏遮罩」。Root 模式下该按钮变为「立即重连服务」，无需进系统设置。
2. 点「选择监控的应用」，用搜索框按应用名或包名找到目标应用并勾选（可多选）。
3. 回到主界面，在「已设置应用」栏**点选一个应用**——这就是接下来要编辑的配置（`← 当前`）。未配置过的应用会显示「全新配置」。
4. 点「添加遮挡条」→「开始编辑」：拖动主体移动，拖四角缩放；按需选颜色预设、调不透明度。
5. 点「完成编辑」，进入目标 App 验证效果。
6. 横屏状态下重复第 4 步可单独调整横屏布局；两套布局互不干扰。

> 编辑态下遮罩会常驻以便调整；点「完成编辑」后，遮罩只在目标应用前台显示。

---

## 配置存储

全部存放在 `SharedPreferences`（`burninmask_prefs`）：

| 键 | 含义 |
| --- | --- |
| `layout_<pkg>_port` / `layout_<pkg>_land` | 指定应用在竖屏 / 横屏下的遮挡条布局 |
| `bars` | 当前工作副本（正在显示的布局） |
| `targets` | 被监控的应用包名集合 |
| `edit_pkg` | 设置页正在编辑配置的应用 |
| `active_pkg` | 运行时当前布局归属的应用 |
| `editing` / `enabled` | 是否处于编辑态 / 是否启用 |
| `mode` | 运行模式：`normal`（默认）/ `root` |

---

## 省电设计

- 不使用 `Handler` / 定时器 / 轮询：三星等机型后台冻结会让延迟回调失效，且定时器本身产生唤醒；收到真实离开事件即时隐藏，既正确又省电。
- 内外屏与方向检测靠系统 `onConfigurationChanged` 回调 + `WindowManager` 一次实时读取，无额外唤醒；跨屏缩放只用已记录的尺寸和本地计算，不查 OFF 屏幕、不增 Binder 调用。
- 窗口列表按需查询：`getWindows()` 只在「疑似离开」「目标 App 事件前台核对」或「离开后目标 App 补发事件」时调用，`lastWindowCheck` 时间戳节流 800ms；高频系统临时层事件先用纯字符串判断短路，不订阅 `typeWindowsChanged`、不常驻抓取视图树。转场瞬间列表滞后时才按需查一次 `rootInActiveWindow` 兜底，桌面空闲零查询。
- 桌面判定结合窗口 z 序：`getWindows()` 按从底到顶排列，桌面窗口位于所有应用窗口之上即判定回到桌面；既挡住 Home 退场动画中残留目标窗口把遮罩重新拉回桌面，也能在 Home 手势未派发桌面窗口事件时靠目标 App 残留事件核对出来，同时不会误伤控制中心 / 通知栏 / 音量面板覆盖。
- `targets` / `enabled` / `editing` 缓存在内存，事件回调不读磁盘。
- 结构（编辑态 / 颜色 / 条数）变化才重建 View，几何变化只走 `updateViewLayout`。
- 隐藏时 `removeView` 彻底释放窗口，而非 `GONE` 留空壳；非目标应用时零 overlay 窗口、零合成层开销。
- 纯色矩形绘制不开抗锯齿；高频日志默认关闭（`DEBUG_LOG = false`，排查时改 true 重编译）。

---

## 项目结构

```
BurnInMask/
├── app/
│   ├── build.gradle.kts                 # AGP 8.5.2 / Kotlin 1.9.24 / R8 / debug 签名 release
│   ├── proguard-rules.pro               # 保留反射实例化的 Service/Activity 与 MaskBar
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── kotlin/com/example/burninmask/
│       │   ├── MainActivity.kt           # 配置管理 UI、已设置应用栏、编辑入口
│       │   ├── AppListActivity.kt        # 应用选择 + 搜索
│       │   ├── MaskAccessibilityService.kt  # 事件过滤、内外屏/方向槽位切换、即时显示/隐藏
│       │   ├── MaskView.kt              # 可拖拽 / 四角缩放的遮挡条 View
│       │   ├── RootBridge.kt            # Root 模式：su 写回无障碍服务开关
│       │   └── Prefs.kt                 # 布局序列化、按应用×内外屏×方向存取、旧配置迁移
│       └── res/                         # 少量原生资源（布局 / 主题 / 无障碍配置 / 图标）
├── build.gradle.kts
├── settings.gradle.kts
├── gradle.properties
└── gradle/wrapper/gradle-wrapper.properties   # Gradle 8.9
```

---

## 常见问题 / 排查

| 现象 | 原因 | 处理方式 |
| --- | --- | --- |
| 进入目标 App 约 1 秒后遮罩消失 | 自身 overlay View 与系统悬浮层（如三星 `com.samsung.android.sidegesturepad` 的 `android.widget.FrameLayout`）派发窗口事件，被误判为离开 | 忽略自身包名与通用控件类名，见 `isTransientWindow()` |
| 退出应用后遮罩不消失 | 后台冻结导致 `Handler.postDelayed` 延迟回调失效 | 已改为收到真实离开事件即时隐藏 |
| 按 Home 后遮罩又被加回 | 目标 App 延迟补发一帧窗口事件；或 Home 退场动画期间窗口列表仍含目标窗口 | 桌面事件直接判离开；补发的残留事件按 `getWindows()` + 活动窗口根包名辨别，窗口不在屏幕即忽略，不使用定时器 |
| 切到桌面再快速回抖音遮罩消失 | 旧版用 2000ms 盲时间抑制残留事件，把快速切回的真实进入一起吞掉；且 resume 已存活 Activity 时系统可能不再派发目标窗口状态事件 | 改用窗口信号辨别残留事件；通过已有事件流与 `onConfigurationChanged` 补漏，零轮询、零定时器 |
| 在目标 App 内调节音量时遮罩消失 | 三星 OneUI 音量面板 `VolumeStarStandardWindow`（`com.android.systemui`，`ty=VOLUME_OVERLAY`）会主动派发 `TYPE_WINDOW_STATE_CHANGED`，包名不在监控列表且类名未命中旧过滤规则，被误判为离开 | `isTransientWindow()` 同时按系统 UI 包名与通用控件/面板类名过滤，音量面板、通知栏、输入法等临时层一律忽略；窗口列表仍含目标窗口或只剩系统层时判为覆盖而非切出 |
| 分屏 / 多窗口（含浮窗）后遮罩消失 | 另一半应用获得焦点时系统派发 `TYPE_WINDOW_STATE_CHANGED`，旧逻辑把任何非目标窗口事件都当作离开，目标 App 其实仍在屏幕上 | 用 `getWindows()` 查当前屏幕上的交互窗口，只要目标 App 窗口仍在就忽略伴随事件；窗口列表按需查询并节流 800ms，无轮询、无定时器。真机验证：抖音 + 微信分屏/浮窗，点微信里的页面（`com.tencent.mm.plugin.ting.TingFlutterActivity`）遮罩保持 |
| 横屏调完，竖屏布局被覆盖 | 用方向缓存作为写入依据 | 写入槽位一律实时计算，按 `inner/outer × port/land` 分开 |
| 折叠后内屏遮罩位置错位 | 内屏与外屏尺寸不同，共用一套绝对坐标 | 四槽位独立记忆；折叠/展开自动切到对应屏幕，新槽位首次为空时按两屏尺寸比例缩放出起点，再单独微调 |
| 折叠屏方向判断不准 | `configuration.orientation` 与实际显示不一致 | 改用 `WindowManager` 实际宽高与密度判断 |
| 完全退出（强制停止 / 划掉最近任务）后重进，配置还在但遮罩不显示 | 系统会停止无障碍服务，设置里的开关记录却可能残留，App 误报「已开启」而服务实际未绑定，收不到窗口事件 | 普通模式：三态检测服务真实运行状态并弹窗引导，到系统设置把「烧屏遮罩」关闭再重新打开，配置不会丢；Root 模式：打开 App 自动重连，无需手动；临时重连可用 `adb shell settings put secure enabled_accessibility_services com.example.burninmask/com.example.burninmask.MaskAccessibilityService` |
| Root 模式提示未取得授权 | `su` 不存在、KernelSU/Magisk 未授权或授权弹窗超时（8 秒看门狗） | 确认已临时 root 并允许本 App 的 su 请求；或切回普通模式手动开启 |
| 重连成功但遮罩没立刻出现 | 系统重新绑定无障碍服务时不会补发当前前台窗口事件 | 切到目标 App 产生一次窗口事件即可，无需再重连 |

---

## 已知限制

- 依赖无障碍服务：普通模式下被系统回收、强制停止或重启后，需重新开启一次服务；Root 模式打开一次 App 即可自动重连，但仍无法在 App 完全不启动时自恢复（不做常驻守护，避免耗电）。
- 使用 `QUERY_ALL_PACKAGES` 才能列出全部已安装应用；若上架应用商店需说明用途。
- 遮挡条是纯视觉覆盖，不改变屏幕亮度、不干预应用绘制；编辑态之外不拦截触摸。
- 遮挡条使用**全屏绝对坐标**：分屏 / 自由窗口下虽不会消失，但仍按整块屏幕坐标绘制，可能延伸覆盖到另一半应用区域。若需要按半屏 bounds 裁剪，需另行改造布局存储与绘制。
- 仅在普通应用界面生效，锁屏、系统 UI 不覆盖。
- release 用 debug keystore 签名，仅自用 / 测试；正式分发请替换签名。
- 已在三星 SM-F9680（Android 14）无线调试环境下验证，含内屏/外屏折叠切换、横竖屏、分屏、控制中心等场景。

---

## 关于

本项目基于三星 Trifold（SM-F9680）开发，其他机型自测。
不同厂商对无障碍服务、窗口事件与后台策略的实现差异较大，若遇到遮罩不显示、退出不消失或方向判断异常，可参考上文「常见问题 / 排查」。

---

## 仓库

- GitHub：https://github.com/zmw-vs/BurnInMask
- Gitee：https://gitee.com/zmwhelloword/BurnInMask

---

## License

MIT，详见 [LICENSE](LICENSE)。
