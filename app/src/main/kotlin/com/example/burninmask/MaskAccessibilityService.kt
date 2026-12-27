package com.example.burninmask

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.SharedPreferences
import android.graphics.PixelFormat
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent

/**
 * 无障碍服务：在目标 App 前台时显示遮挡条，退出立即隐藏。
 * 每个 App、每个「内外屏 × 横竖屏」槽位独立记忆自己的遮挡条布局。
 * 使用 TYPE_ACCESSIBILITY_OVERLAY，无需 root、无需悬浮窗权限。
 *
 * 四槽位独立记忆的关键：
 * - 槽位的读取与写入一律"实时计算"（Prefs.screenInfo），绝不依赖缓存值。
 *   缓存 appliedSlot 只用于检测"屏幕是否变化"，变化时载新槽位。
 *   即使折叠或旋转发生在设置页、目标 App 窗口事件没来，
 *   拖动写入也会落到正确的槽位，不会互相覆盖。
 * - onConfigurationChanged 作为系统回调可靠感知折叠/旋转（零轮询、零耗电）。
 *
 * 省电设计：
 * 1. 不使用 Handler 定时器 —— 三星后台冻结会让延迟回调失效，且定时器本身产生唤醒。
 *    收到真实离开事件即时隐藏，既正确又省电。
 * 2. 高频配置（targets/enabled/editing）缓存在内存，事件回调不读磁盘。
 * 3. 内外屏与方向在同一次 WindowManager 读取中得出 + 系统配置回调，无轮询、无定时器。
 * 4. 高频日志默认关闭，仅保留关键节点。
 * 5. 隐藏时 removeView 彻底释放窗口，非目标 App 时零合成层。
 * 6. 窗口列表只在"疑似离开"、目标 App 事件前台核对或离开后补发事件时按需查询一次 getWindows()，
 *    单次遍历得出全部信号；高频事件用时间戳节流（800ms），不订阅 typeWindowsChanged，
 *    无常驻唤醒。桌面事件结合包名/类名与窗口 z 序（桌面是否盖在目标之上）双重判定，
 *    避免 OneUI 控制中心借用 launcher 包名误判，也避免 Home 退场动画把遮罩拉回桌面。
 *    系统面板（控制中心/通知栏/音量）覆盖时 OneUI 会把应用窗口移出交互窗口列表，
 *    此时按"没有其它应用窗口出现"判定为覆盖而非切出，不额外增加任何查询。
 * 7. 离开后快速切回或转场瞬间 getWindows() 可能滞后，此时才按需查一次活动窗口根包名
 *    作兜底；桌面空闲时零查询、零唤醒。
 */
class MaskAccessibilityService : AccessibilityService() {

    private lateinit var wm: WindowManager
    private val views = LinkedHashMap<Int, MaskView>()
    private var signature = ""
    private var currentPackage: String? = null
    private var activePackage: String? = null   // 当前布局归属的 App
    private var visible = false
    private var applyingLayout = false          // 抑制布局读写触发的 refresh 递归
    private var inTarget = false                // 是否处于目标 App 前台
    // "当前工作布局属于哪个槽位"，仅用于检测内外屏/方向变化以便载新槽位。
    // 绝不作为写入依据——写入一律实时计算（见 MaskView 回调 / MainActivity）。
    private var appliedSlot = ""
    // 无定时器、无轮询：按 Home 后目标 App 的残留事件由窗口信号直接辨别
    // 窗口列表查询节流时间戳：高频系统层事件不重复查 getWindows()（非定时器）
    private var lastWindowCheck = 0L
    // 上一次 scanWindows() 命中的目标 App 包名（单次遍历内复用，无新对象分配）
    private var onScreenTarget: String? = null
    // 由桌面事件明确离开后置位：此后窗口信号补漏必须先确认桌面窗口不再盖在目标窗口之上，
    // 防止 Home 退场动画中目标窗口尚未销毁时把遮罩重新拉回桌面
    private var leftByHome = false

    // ===== 配置内存缓存：避免每次事件都读 SharedPreferences =====
    private var cachedTargets: Set<String> = emptySet()
    private var cachedEnabled = true
    private var cachedEditing = false
    private var cachedEditPkg = ""              // 设置页显式选定的编辑目标

    private val prefListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (applyingLayout) return@OnSharedPreferenceChangeListener
        // 编辑态下折叠/旋转时兜底同步槽位（如设置页重建写 pref）
        syncLayoutSlot()
        when (key) {
            Prefs.KEY_TARGETS -> cachedTargets = Prefs.getTargets(this)
            Prefs.KEY_ENABLED -> cachedEnabled = Prefs.isEnabled(this)
            Prefs.KEY_EDITING -> cachedEditing = Prefs.isEditing(this)
            Prefs.KEY_EDIT_PKG -> {
                val next = Prefs.getEditPkg(this)
                if (next != cachedEditPkg) {
                    cachedEditPkg = next
                    // 用户点了「已设置应用」栏：切换到该应用的配置。
                    // 没有配置则清空工作副本 = 全新配置，绝不残留上一个应用的遮挡条。
                    if (cachedEditing && next.isNotEmpty()) {
                        loadLayoutFor(next, appliedSlot, seedIfEmpty = false)
                    }
                    if (DEBUG_LOG) Log.d(TAG, "edit pkg -> $next")
                }
            }
        }
        refresh()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        // 让 getWindows() 能拿到当前屏幕上的交互窗口列表（分屏时两个 App 窗口都在）。
        // 仅按需查询，不订阅 typeWindowsChanged，无常驻唤醒/轮询。
        serviceInfo = serviceInfo.apply {
            flags = flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        Prefs.migrateIfNeeded(this)
        loadCache()
        appliedSlot = Prefs.screenInfo(this).slot
        activePackage = Prefs.getActivePkg(this).ifEmpty { null }
        // 服务启动时：编辑态优先加载显式编辑目标；否则按运行时归属加载
        val startPkg = if (cachedEditing) cachedEditPkg else activePackage
        // 服务重启时只在该应用确实存过布局时预加载：
        // 绝不因"该槽位无配置"清空工作副本，也绝不把当前工作副本当种子写进新槽位
        // （否则会把上一次的布局污染到另一个屏幕 / 方向 / 应用）。
        if (startPkg != null && Prefs.hasConfig(this, startPkg, appliedSlot)) {
            loadLayoutFor(startPkg, appliedSlot)
        }
        Prefs.register(this, prefListener)
        refresh()
        if (DEBUG_LOG) Log.d(TAG, "service connected slot=$appliedSlot pkg=$startPkg")
    }

    /**
     * 系统配置变化回调：折叠/展开 / 旋转屏幕时触发。
     * 这是可靠感知槽位变化的途径（无需轮询、无需定时器）。
     */
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        syncLayoutSlot()
        // 折叠/旋转是低频系统回调，绕过节流核对一次，避免快速切回时撞上 800ms 节流窗口
        if (!inTarget) tryEnterFromWindowSignal(force = true)
        refresh()
        if (DEBUG_LOG) Log.d(TAG, "onConfigurationChanged slot=$appliedSlot")
    }

    private fun loadCache() {
        cachedTargets = Prefs.getTargets(this)
        cachedEnabled = Prefs.isEnabled(this)
        cachedEditPkg = Prefs.getEditPkg(this)
        // 编辑态必须有显式编辑目标才有意义；强停后残留的 editing=true 不能让服务卡在编辑态
        cachedEditing = Prefs.isEditing(this) && cachedEditPkg.isNotEmpty()
    }

    /**
     * 检测内外屏/方向变化并切换槽位。
     * 所有拖动修改在 MaskView 回调里已按实时槽位写入，工作副本只是当前显示，
     * 因此反复调用本函数只是幂等重载已有布局，绝不互相覆盖、不产生脏数据。
     * 跨内外屏且新槽位无配置时，按屏幕比例缩放旧布局作一次性种子，避免折叠后整体错位。
     */
    private fun syncLayoutSlot(): Boolean {
        val info = Prefs.screenInfo(this)
        val real = info.slot
        if (real == appliedSlot) return false
        val prevSlot = appliedSlot
        appliedSlot = real
        val crossScreen = prevSlot.isNotEmpty() &&
            prevSlot.substringBefore('_') != real.substringBefore('_')
        activePackage?.let { loadLayoutFor(it, real, crossScreen = crossScreen) }
        if (DEBUG_LOG) Log.d(TAG, "slot -> $real (${info.w}x${info.h}) cross=$crossScreen")
        return true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val pkg = event.packageName?.toString() ?: return
        // 忽略自身：TYPE_ACCESSIBILITY_OVERLAY 的遮罩 View 添加/更新会派发自身窗口事件
        if (pkg == packageName) return
        if (cachedTargets.isEmpty()) return

        val cls = event.className?.toString() ?: ""
        if (DEBUG_LOG) Log.d(TAG, "evt pkg=$pkg cls=$cls inTarget=$inTarget")

        if (cachedTargets.contains(pkg)) {
            val now = System.currentTimeMillis()
            // 即使 inTarget=true，也按需核对桌面是否已在前台：
            // Home 手势有时不派发桌面窗口事件，只派发目标 App 的后台残留事件；
            // 若不核对就会把遮罩一直挂在桌面。800ms 节流，事件驱动、无定时器/轮询。
            if (inTarget && !cachedEditing && now - lastWindowCheck >= WINDOW_CHECK_THROTTLE_MS) {
                val flags = scanWindows()
                lastWindowCheck = now
                if ((flags and WIN_HOME_FRONT) != 0) {
                    if (DEBUG_LOG) Log.d(TAG, "leave by front check: $pkg")
                    inTarget = false
                    leftByHome = true
                    activePackage?.let { saveLayoutFor(it, appliedSlot) }
                    setVisible(false)
                    return
                }
            }
            // 按 Home 后目标 App 会补发残留的窗口事件。不再用 2 秒盲时间抑制
            // （会把"快速切回目标 App"的真实进入一起吞掉），改为按需看一次窗口列表：
            // 只有明确拿到列表且其中没有目标窗口，才判为残留事件忽略。
            if (!inTarget) {
                val flags = scanWindows()
                lastWindowCheck = System.currentTimeMillis()
                // 桌面窗口在目标窗口之上：这是 Home 退场期间的残留事件，绝不重新进入
                if ((flags and WIN_HOME_FRONT) != 0) {
                    if (DEBUG_LOG) Log.d(TAG, "ignore stale target event: home above $pkg")
                    return
                }
                if ((flags and WIN_LIST_OK) != 0 && (flags and WIN_TARGET) == 0) {
                    // getWindows() 在转场瞬间可能尚未列出目标窗口，用活动窗口根包名兜底
                    val activeRootPkg = try { rootInActiveWindow?.packageName?.toString() } catch (_: Exception) { null }
                    if (activeRootPkg != pkg) {
                        if (DEBUG_LOG) Log.d(TAG, "ignore stale target event: $pkg cls=$cls active=$activeRootPkg")
                        return
                    }
                }
            }
            // 进入/切换目标 App 时先校准方向（实时读，零额外唤醒）
            syncLayoutSlot()
            // 编辑态：布局归属完全由「已设置应用」栏的 edit_pkg 决定，
            // 前台窗口事件不得抢占，否则点着抖音配置切到快手就把归属改了。
            if (!cachedEditing) {
                if (!inTarget || pkg != activePackage) {
                    loadLayoutFor(pkg, appliedSlot)
                    if (DEBUG_LOG) Log.d(TAG, "enter target: $pkg ($appliedSlot)")
                }
                inTarget = true
            }
            leftByHome = false
            currentPackage = pkg
            showMask()
        } else {
            // 非目标窗口事件：分屏/多窗口下另一半应用、音量面板/通知栏/输入法等
            // 系统临时层都不代表离开；只有"目标 App 窗口已不在屏幕上"才算真实切出。
            if (inTarget && !cachedEditing) {
                val now = System.currentTimeMillis()
                val transient = isTransientWindow(pkg, cls)
                // 桌面是明确的离开信号，且 Home 退场动画期间目标窗口可能仍在列表里，
                // 直接判离开，避免遮罩残留在桌面；同时省去这一次 getWindows() 查询。
                val isHomeDirect = isHomePackage(pkg) && cls.contains("Launcher", true)
                var leaveByWindow = false
                if (!isHomeDirect) {
                    // 高频系统层事件节流，避免每个事件都查询窗口列表（省电）；
                    // 桌面包事件不受节流，保证回到桌面一定能被识别
                    if (transient && !isHomePackage(pkg) && now - lastWindowCheck < WINDOW_CHECK_THROTTLE_MS) {
                        if (DEBUG_LOG) Log.d(TAG, "ignore transient: $pkg cls=$cls")
                        return
                    }
                    lastWindowCheck = now
                    // 一次 Binder 查询 + 一次内存遍历，得出全部信号，不增加任何唤醒。
                    val flags = scanWindows()
                    // 桌面窗口在目标窗口之上：即使 OneUI 把该事件包装成 FrameLayout 等系统层类名，
                    // 也是真实回到桌面，不能当作系统面板覆盖。
                    leaveByWindow = (flags and WIN_HOME_FRONT) != 0
                    // 控制中心/通知栏完全展开时 OneUI 会把应用窗口从交互窗口列表移除，
                    // 此时列表里只剩系统层窗口。没有新应用窗口出现就不算切出。
                    val overlayOnly = !leaveByWindow && transient &&
                        (flags and WIN_LIST_OK) != 0 && (flags and WIN_OTHER) == 0
                    if (!leaveByWindow && ((flags and WIN_TARGET) != 0 || overlayOnly)) {
                        if (DEBUG_LOG) Log.d(TAG, "ignore companion: $pkg cls=$cls overlayOnly=$overlayOnly")
                        return
                    }
                }
                if (DEBUG_LOG) Log.d(TAG, "leave target: $pkg cls=$cls home=$isHomeDirect win=$leaveByWindow")
                inTarget = false
                leftByHome = isHomeDirect || leaveByWindow
                activePackage?.let { saveLayoutFor(it, appliedSlot) }
                setVisible(false)
            }
            // 忽略的伴随窗口不更新 currentPackage、不改 inTarget、不动遮罩
            currentPackage = pkg
            // 补漏：从桌面快速切回后台仍存活的目标 Activity 时，系统可能不派发
            // 目标窗口状态事件。借用随后到达的任意窗口事件核对一次窗口信号。
            if (!inTarget && !cachedEditing) tryEnterFromWindowSignal()
        }
    }

    /**
     * 窗口信号补漏：复用现有事件流做一次按需查询（800ms 节流，无轮询/定时器/订阅）。
     * 只有目标 App 的 TYPE_APPLICATION 窗口确实在屏幕上时才进入并显示。
     */
    private fun tryEnterFromWindowSignal(force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastWindowCheck < WINDOW_CHECK_THROTTLE_MS) return
        lastWindowCheck = now
        val flags = scanWindows()
        if ((flags and WIN_HOME_FRONT) != 0) {
            if (DEBUG_LOG) Log.d(TAG, "skip window-signal enter: home above")
            return
        }
        if ((flags and WIN_TARGET) == 0) {
            // 仅在窗口列表没命中时才查活动窗口根包名（正常进入零额外调用）
            val activeRootPkg = try { rootInActiveWindow?.packageName?.toString() } catch (_: Exception) { null }
            if (activeRootPkg != null && cachedTargets.contains(activeRootPkg)) {
                onScreenTarget = activeRootPkg
            } else return
        }
        // 刚由桌面离开：只有活动窗口根确实已回到目标 App 才允许补漏进入，
        // 否则退场动画中残留的目标窗口会让遮罩留在桌面
        if (leftByHome) {
            val activeRootPkg = try { rootInActiveWindow?.packageName?.toString() } catch (_: Exception) { null }
            if (activeRootPkg == null || isHomePackage(activeRootPkg)) return
        }
        val target = onScreenTarget ?: return
        syncLayoutSlot()
        if (target != activePackage) loadLayoutFor(target, appliedSlot)
        inTarget = true
        currentPackage = target
        if (DEBUG_LOG) Log.d(TAG, "enter via window signal: $target")
        showMask()
    }

    /**
     * 识别高频系统临时层，用于节流 getWindows() 以及判定"系统面板覆盖"。
     * 是否真的离开由 scanWindows() 的窗口信号位判定。
     *
     * 判据（纯字符串，无 Binder 调用、无轮询、无定时器）：
     * 1. 系统 UI 层包名：SystemUI、框架 android、系统服务进程。
     * 2. 通用控件/系统类名前缀：android.view./android.widget./android.app./ 等。
     * 3. 面板/弹窗类名关键字：Volume*、Dialog、PopupWindow、Toast、BottomSheet、
     *    输入法、状态栏、锁屏等系统层。
     */
    private fun isTransientWindow(pkg: String, cls: String): Boolean {
        if (pkg == "android" ||
            pkg.startsWith("com.android.systemui") ||
            pkg.startsWith("com.android.server.") ||
            pkg.startsWith("com.android.internal.") ||
            pkg.contains("systemui", true) ||
            pkg.contains("sidegesturepad", true) ||
            pkg.contains("soundassistant", true) ||
            pkg.contains("volume", true)
        ) return true

        if (cls.startsWith("android.view.") ||
            cls.startsWith("android.widget.") ||
            cls.startsWith("android.app.") ||
            cls.startsWith("android.inputmethodservice.") ||
            cls.startsWith("com.android.internal.") ||
            cls.startsWith("com.android.systemui.")
        ) return true

        return cls.contains("Volume", true) ||
            cls.contains("Dialog", true) ||
            cls.contains("PopupWindow", true) ||
            cls.contains("Toast", true) ||
            cls.contains("BottomSheet", true) ||
            cls.contains("InputMethod", true) ||
            cls.contains("StatusBar", true) ||
            cls.contains("NotificationPanel", true) ||
            cls.contains("NotificationShade", true) ||
            cls.contains("QuickSettings", true) ||
            cls.contains("QSPanel", true) ||
            cls.contains("VolumeStar", true) ||
            cls.contains("Keyguard", true)
    }

    private fun isHomePackage(pkg: String): Boolean = pkg.contains("launcher", true)

    /**
     * 一次 Binder 查询 + 一次内存遍历，得出窗口信号位。
     * 只在"疑似离开"时按需查询，事件驱动、无轮询、无定时器、无额外对象分配。
     * 拿不到列表（ROM 限制 / 安全窗口）时 WIN_LIST_OK 不置位，退回即时隐藏，
     * 保证真实切出一定能隐藏。
     */
    private fun scanWindows(): Int {
        onScreenTarget = null
        val wins = try { windows } catch (e: Exception) { null } ?: return 0
        if (DEBUG_LOG) {
            Log.d(TAG, "windows=${wins.size} " + wins.joinToString("|") { w ->
                val p = try { w.root?.packageName?.toString() } catch (e: Exception) { null }
                "t${w.type}:$p"
            })
        }
        if (wins.isEmpty()) return 0
        var flags = WIN_LIST_OK
        var targetIndex = -1
        var homeIndex = -1
        var otherIndex = -1
        var index = 0
        for (w in wins) {
            // 只认 TYPE_APPLICATION 窗口，root 可能取不到（安全窗口 / 窗口正在销毁）
            if (w.type != android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION) continue
            val p = try { w.root?.packageName?.toString() } catch (e: Exception) { null } ?: continue
            if (p == packageName) continue
            val i = index++
            if (cachedTargets.contains(p)) {
                flags = flags or WIN_TARGET
                if (onScreenTarget == null) onScreenTarget = p
                targetIndex = i
            } else if (isHomePackage(p)) {
                homeIndex = i
            } else if (!isTransientWindow(p, "")) {
                flags = flags or WIN_OTHER
                otherIndex = i
            }
        }
        // getWindows() 按 z 序从底到顶排列：桌面窗口位于所有应用窗口之上即桌面在前台
        // （同时覆盖"目标窗口仍在退场动画中"与"目标窗口已消失"两种情形）
        if (homeIndex >= 0 && homeIndex > targetIndex && homeIndex > otherIndex) {
            flags = flags or WIN_HOME_FRONT
        }
        return flags
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        Prefs.unregister(this, prefListener)
        if (::wm.isInitialized) removeAllViews()
        super.onDestroy()
    }

    /** 把当前工作布局写入指定 App + 槽位的持久化存储 */
    private fun saveLayoutFor(pkg: String, slot: String) {
        applyingLayout = true
        try {
            Prefs.setBarsFor(this, pkg, slot, Prefs.getBars(this))
            Prefs.setActivePkg(this, pkg)
        } finally {
            applyingLayout = false
        }
    }

    /**
     * 加载指定 App 在给定槽位上的布局到工作副本。
     * @param seedIfEmpty 该槽位无配置时是否生成种子。
     *   同屏旋转 / 进入目标时 true；切换编辑目标 / 新应用时 false（全新配置）。
     * @param crossScreen 是否刚跨内外屏。此时从另一块屏同方向的持久配置按比例缩放，
     *   绝不直接套用另一块屏的绝对坐标。
     */
    private fun loadLayoutFor(
        pkg: String,
        slot: String,
        seedIfEmpty: Boolean = true,
        crossScreen: Boolean = false
    ) {
        activePackage = pkg
        applyingLayout = true
        try {
            val info = Prefs.screenInfo(this)
            Prefs.recordScreenSize(this, slot, info)
            var saved = Prefs.getBarsFor(this, pkg, slot)
            if (saved.isEmpty() && seedIfEmpty && !Prefs.hasSlotKey(this, pkg, slot)) {
                val seed = if (crossScreen) Prefs.seedFromOtherScreen(this, pkg, slot, info) else Prefs.getBars(this)
                if (seed.isNotEmpty()) {
                    Prefs.setBarsFor(this, pkg, slot, seed)
                    saved = seed
                }
            }
            // saved 为空时同样写入：清空工作副本，保证新应用是"完全新的配置"
            Prefs.setBars(this, saved)
            Prefs.setActivePkg(this, pkg)
            if (DEBUG_LOG) Log.d(TAG, "loadLayout $pkg/$slot bars=${saved.size} seed=$seedIfEmpty cross=$crossScreen")
        } finally {
            applyingLayout = false
        }
    }

    private fun showMask() {
        if ((inTarget && cachedEnabled) || cachedEditing) {
            buildOrUpdateViews()
            setVisible(true)
        } else {
            setVisible(false)
        }
    }

    private fun refresh() {
        if (cachedEditing) {
            // 编辑态：布局归属由用户在「已设置应用」栏显式指定，
            // 不再根据前台窗口猜，保证"点抖音就是抖音配置、点快手就是全新配置"。
            if (cachedEditPkg.isNotEmpty() && cachedEditPkg != activePackage) {
                loadLayoutFor(cachedEditPkg, appliedSlot, seedIfEmpty = false)
            }
            buildOrUpdateViews()
            setVisible(true)
        } else {
            if (inTarget) {
                val cur = currentPackage
                if (cur != null && cachedTargets.contains(cur) && cur != activePackage) {
                    loadLayoutFor(cur, appliedSlot)
                }
            }
            showMask()
        }
    }

    /** 结构（编辑态/颜色/条数）变化才重建 View，几何变化只更新布局参数。 */
    private fun buildOrUpdateViews() {
        val bars = Prefs.getBars(this)
        val edit = cachedEditing
        val sig = "$edit|" + bars.joinToString(";") { "${it.id}:${it.color}" }

        if (sig != signature) {
            removeAllViews()
            signature = sig
            for (bar in bars) {
                val view = MaskView(this, bar, edit) { changed ->
                    val all = Prefs.getBars(this@MaskAccessibilityService).toMutableList()
                    val idx = all.indexOfFirst { it.id == changed.id }
                    if (idx >= 0) {
                        all[idx] = changed.copy()
                        applyingLayout = true
                        try {
                            Prefs.setBars(this@MaskAccessibilityService, all)
                            // 编辑态写"用户点选的配置"，运行态写"当前归属 App"
                            val targetPkg = if (cachedEditing) cachedEditPkg else (activePackage ?: "")
                            if (targetPkg.isNotEmpty()) {
                                // 关键：槽位实时计算，绝不依赖缓存——
                                // 否则外屏/横屏拖动的坐标会被写进内屏/竖屏槽位并覆盖布局。
                                val realSlot = Prefs.slot(this@MaskAccessibilityService)
                                Prefs.setBarsFor(this@MaskAccessibilityService, targetPkg, realSlot, all)
                            }
                        } finally {
                            applyingLayout = false
                        }
                    }
                    views[changed.id]?.let { v -> updateLayout(v, changed) }
                }
                try {
                    wm.addView(view, makeParams(bar, edit))
                    views[bar.id] = view
                } catch (e: Exception) {
                    if (DEBUG_LOG) Log.e(TAG, "addView failed: ${e.message}")
                }
            }
        } else {
            for (bar in bars) {
                val view = views[bar.id] ?: continue
                updateLayout(view, bar)
                view.updateStyle(bar.color)
            }
        }
    }

    private fun makeParams(bar: MaskBar, edit: Boolean): WindowManager.LayoutParams {
        val flags = if (edit) {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        } else {
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS
        }
        return WindowManager.LayoutParams(
            bar.w,
            bar.h,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = bar.x
            y = bar.y
        }
    }

    private fun updateLayout(view: MaskView, bar: MaskBar) {
        val lp = view.layoutParams as? WindowManager.LayoutParams ?: return
        if (lp.width == bar.w && lp.height == bar.h && lp.x == bar.x && lp.y == bar.y) return
        lp.width = bar.w
        lp.height = bar.h
        lp.x = bar.x
        lp.y = bar.y
        try {
            wm.updateViewLayout(view, lp)
        } catch (e: Exception) {
            if (DEBUG_LOG) Log.e(TAG, "updateViewLayout failed: ${e.message}")
        }
    }

    private fun setVisible(value: Boolean) {
        if (visible == value) return
        visible = value
        if (!value) {
            // 彻底移除窗口，而非 GONE 留空壳：非目标 App 时零 overlay 窗口、
            // 零合成层开销。重建成本极低（几个 drawRect），换来持续省电。
            removeAllViews()
        }
        if (DEBUG_LOG) Log.d(TAG, "setVisible: $value")
    }

    private fun removeAllViews() {
        for (view in views.values) {
            try {
                wm.removeView(view)
            } catch (e: Exception) {
                if (DEBUG_LOG) Log.e(TAG, "removeView failed: ${e.message}")
                try {
                    wm.removeViewImmediate(view)
                } catch (e2: Exception) {
                    if (DEBUG_LOG) Log.e(TAG, "removeViewImmediate failed: ${e2.message}")
                }
            }
        }
        views.clear()
        signature = ""
    }

    companion object {
        private const val TAG = "BurnInMask"
        // 调试日志开关：日常 false 省电，排查时改 true 重编译
        private const val DEBUG_LOG = false
        // 窗口列表查询的最小间隔：限制 getWindows() 频率，无轮询、无定时器
        private const val WINDOW_CHECK_THROTTLE_MS = 800L
        // scanWindows() 的信号位：拿到非空列表 / 有目标 App 窗口 / 有其它应用窗口
        private const val WIN_LIST_OK = 1
        private const val WIN_TARGET = 2
        private const val WIN_OTHER = 4
        private const val WIN_HOME_FRONT = 8
    }
}
