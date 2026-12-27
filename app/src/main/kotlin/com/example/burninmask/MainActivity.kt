package com.example.burninmask

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.provider.Settings
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    private lateinit var statusText: TextView
    private lateinit var targetText: TextView
    private lateinit var configTitle: TextView
    private lateinit var configRow: LinearLayout
    private lateinit var alphaText: TextView
    private lateinit var alphaSeek: SeekBar
    private lateinit var colorRow: LinearLayout
    private lateinit var barList: LinearLayout
    private lateinit var btnEdit: Button
    private lateinit var btnModeNormal: Button
    private lateinit var btnModeRoot: Button
    private lateinit var btnOpenAccess: Button
    private lateinit var modeHint: TextView

    private var baseRgb = Color.parseColor("#000000")
    private var alpha = 255
    private var warnedNotRunning = false
    private var rootBusy = false
    private val createdAt = System.currentTimeMillis()

    private enum class ServiceState { ON, OFF, NOT_RUNNING }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Prefs.migrateIfNeeded(this)
        setContentView(R.layout.activity_main)

        // 冷启动（进程被强制停止 / 划掉最近任务后重新进入）：清掉残留的编辑态。
        // 否则服务重启后会一直停在编辑态，前台窗口事件不再驱动遮罩显示。
        if (savedInstanceState == null) {
            Prefs.setEditing(this, false)
        }

        statusText = findViewById(R.id.statusText)
        targetText = findViewById(R.id.targetText)
        configTitle = findViewById(R.id.configTitle)
        configRow = findViewById(R.id.configRow)
        alphaText = findViewById(R.id.alphaText)
        alphaSeek = findViewById(R.id.alphaSeek)
        colorRow = findViewById(R.id.colorRow)
        barList = findViewById(R.id.barList)
        btnEdit = findViewById(R.id.btnEdit)
        btnModeNormal = findViewById(R.id.btnModeNormal)
        btnModeRoot = findViewById(R.id.btnModeRoot)
        btnOpenAccess = findViewById(R.id.btnOpenAccess)
        modeHint = findViewById(R.id.modeHint)

        // 首次进入：让工作副本与编辑目标一致
        syncWorkCopy()

        val bars = Prefs.getBars(this)
        if (bars.isNotEmpty()) {
            val c = bars[0].color
            baseRgb = c and 0x00FFFFFF
            alpha = c ushr 24
        }
        alphaSeek.progress = alpha
        alphaText.text = "不透明度：$alpha / 255"

        setupColors()
        setupAlpha()
        setupButtons()
        refreshUI()
    }

    override fun onResume() {
        super.onResume()
        syncWorkCopy()
        refreshUI()
        autoReconnectIfNeeded(false)
    }

    /**
     * Root 模式：打开设置页且服务未运行时，用 su 把服务写回 secure settings，
     * 让系统自动重新绑定，无需用户去系统设置里关一次再开。
     * 只在此时执行一次，无常驻进程 / 无轮询 / 无定时器。
     * @param manual 用户主动点「立即重连」时，即使服务看起来正常也执行一次并给出结果。
     */
    private fun autoReconnectIfNeeded(manual: Boolean) {
        if (!Prefs.isRootMode(this) || rootBusy) return
        if (!manual && serviceState() == ServiceState.ON) return
        rootBusy = true
        refreshUI()
        Thread {
            val ok = RootBridge.reconnect(this@MainActivity)
            // 系统绑定服务是异步的，给一点落库时间再复查，避免误报
            try {
                Thread.sleep(1200)
            } catch (_: Exception) {
            }
            runOnUiThread {
                rootBusy = false
                refreshUI()
                if (ok && serviceState() == ServiceState.ON) {
                    Toast.makeText(this, "已自动重连无障碍服务", Toast.LENGTH_SHORT).show()
                } else if (ok) {
                    Toast.makeText(this, "已写入设置，服务正在绑定，稍等片刻再验证", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(this, "未取得 root 授权或重连失败：请确认已临时 root 并允许 su，或切回普通模式手动开启", Toast.LENGTH_LONG).show()
                }
            }
        }.apply { isDaemon = true }.start()
    }

    /**
     * 让工作副本与"当前编辑目标 + 当前方向"保持一致。
     * 从应用选择页勾选新应用返回、或屏幕旋转回来时都会走到这里，
     * 保证 UI 显示的就是所选应用的配置（新应用则是空 = 全新配置）。
     */
    private fun syncWorkCopy() {
        val targets = Prefs.getTargets(this)
        var pkg = Prefs.getEditPkg(this)
        if (pkg.isEmpty() || !targets.contains(pkg)) {
            pkg = targets.minByOrNull { appLabel(it) } ?: ""
            Prefs.setEditPkg(this, pkg)
        }
        if (pkg.isNotEmpty()) {
            val info = Prefs.screenInfo(this)
            Prefs.recordScreenSize(this, info.slot, info)
            var bars = Prefs.getBarsFor(this, pkg, info.slot)
            if (bars.isEmpty() && !Prefs.hasSlotKey(this, pkg, info.slot)) {
                bars = Prefs.seedFromOtherScreen(this, pkg, info.slot, info)
                if (bars.isNotEmpty()) Prefs.setBarsFor(this, pkg, info.slot, bars)
            }
            Prefs.setBars(this, bars)
        }
    }

    /** 切换到某个应用的配置：设置编辑目标 + 加载其布局（新应用则清空 = 全新配置） */
    private fun selectApp(pkg: String) {
        Prefs.setEditPkg(this, pkg)
        val slot = Prefs.slot(this)
        val saved = Prefs.getBarsFor(this, pkg, slot)
        Prefs.setBars(this, saved)
        // 服务通过 edit_pkg 的 pref 回调同步加载，无需额外通知
        refreshUI()
        val name = appLabel(pkg)
        if (Prefs.hasConfig(this, pkg, slot)) {
            Toast.makeText(this, "已载入「$name」的配置", Toast.LENGTH_SHORT).show()
        } else {
            Toast.makeText(this, "「$name」是全新配置，请添加遮挡条", Toast.LENGTH_SHORT).show()
        }
    }

    private fun setupColors() {
        val presets = listOf(
            "纯黑" to Color.parseColor("#000000"),
            "深灰" to Color.parseColor("#1A1A1A"),
            "藏青" to Color.parseColor("#0A1128"),
            "深棕" to Color.parseColor("#241A12")
        )
        for ((name, rgb) in presets) {
            val b = Button(this).apply {
                text = name
                textSize = 12f
                isAllCaps = false
                setBackgroundColor(rgb or 0xFF000000.toInt())
                setTextColor(Color.WHITE)
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                ).apply {
                    rightMargin = if (name != presets.last().first) dp(6) else 0
                }
                setOnClickListener {
                    baseRgb = rgb
                    applyStyle()
                }
            }
            colorRow.addView(b)
        }
    }

    private fun setupAlpha() {
        alphaSeek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                alpha = p
                alphaText.text = "不透明度：$alpha / 255"
                if (fromUser) applyStyle()
            }

            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
    }

    /** 写入当前工作布局，并同步到"编辑目标应用 + 实时方向"的持久化槽位 */
    private fun persistBars(bars: List<MaskBar>) {
        Prefs.setBars(this, bars)
        val pkg = Prefs.getEditPkg(this)
        if (pkg.isNotEmpty()) {
            Prefs.setBarsFor(this, pkg, Prefs.slot(this), bars)
        }
    }

    private fun applyStyle() {
        val color = (alpha shl 24) or (baseRgb and 0x00FFFFFF)
        val bars = Prefs.getBars(this).map { it.copy(color = color) }
        persistBars(bars)
    }

    private fun setupButtons() {
        btnOpenAccess.setOnClickListener {
            if (Prefs.isRootMode(this)) autoReconnectIfNeeded(true)
            else startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
        btnModeNormal.setOnClickListener {
            Prefs.setMode(this, Prefs.MODE_NORMAL)
            refreshUI()
            Toast.makeText(this, "已切换普通模式", Toast.LENGTH_SHORT).show()
        }
        btnModeRoot.setOnClickListener {
            Prefs.setMode(this, Prefs.MODE_ROOT)
            refreshUI()
            Toast.makeText(this, "已切换 Root 模式，正在自动重连服务", Toast.LENGTH_SHORT).show()
            autoReconnectIfNeeded(false)
        }
        findViewById<Button>(R.id.btnAbout).setOnClickListener { showAbout() }
        findViewById<Button>(R.id.btnPickApps).setOnClickListener {
            startActivity(Intent(this, AppListActivity::class.java))
        }
        findViewById<Button>(R.id.btnClearConfig).setOnClickListener {
            val pkg = Prefs.getEditPkg(this)
            if (pkg.isEmpty()) {
                Toast.makeText(this, "请先选择一个应用", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            Prefs.clearConfig(this, pkg)
            Prefs.setBars(this, emptyList())
            refreshUI()
            Toast.makeText(this, "已清空「${appLabel(pkg)}」的配置", Toast.LENGTH_SHORT).show()
        }
        findViewById<Button>(R.id.btnAddBar).setOnClickListener {
            val pkg = Prefs.getEditPkg(this)
            if (pkg.isEmpty()) {
                Toast.makeText(this, "请先在“选择监控的应用”里勾选一个应用", Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            val bars = Prefs.getBars(this).toMutableList()
            val id = (bars.maxOfOrNull { it.id } ?: 0) + 1
            val dm = resources.displayMetrics
            val color = (alpha shl 24) or (baseRgb and 0x00FFFFFF)
            bars.add(
                MaskBar(
                    id,
                    dm.widthPixels / 4,
                    dm.heightPixels / 4,
                    dm.widthPixels / 2,
                    dp(140),
                    color
                )
            )
            persistBars(bars)
            refreshUI()
            Toast.makeText(this, "已添加遮挡条，点“开始编辑”调整位置", Toast.LENGTH_SHORT).show()
        }
        btnEdit.setOnClickListener {
            val next = !Prefs.isEditing(this)
            Prefs.setEditing(this, next)
            btnEdit.text = if (next) "完成编辑" else "开始编辑"
            if (next) {
                Toast.makeText(
                    this,
                    "正在编辑「${appLabel(Prefs.getEditPkg(this))}」的配置：拖动主体移动，拖四角缩放；调好后点“完成编辑”",
                    Toast.LENGTH_LONG
                ).show()
            }
        }
    }

    /** 静态信息弹窗。版本号取安装包 versionName，构建时间取编译期写入的字符串资源。 */
    private fun showAbout() {
        val version = try {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0).versionName ?: "1.0"
        } catch (_: Exception) {
            "1.0"
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("关于烧屏遮罩")
            .setMessage(
                "版本：$version\n" +
                    "发布包：BurnInMask-release-1.0.apk\n" +
                    "构建时间：${getString(R.string.build_time)}\n" +
                    "开发者：zmw\n\n" +
                    "按「应用 × 屏幕方向」独立记忆的可调节遮挡条，只在目标应用前台显示，退出立即消失。\n" +
                    "零第三方依赖、无需 root、无需悬浮窗权限；无 Handler 定时器、无轮询、无常驻唤醒。\n\n" +
                    "基于三星 Trifold（SM-F9680）开发，其他机型自测。\n\n" +
                    "GitHub：https://github.com/zmw-vs/BurnInMask\n" +
                    "Gitee：https://gitee.com/zmwhelloword/BurnInMask"
            )
            .setPositiveButton("知道了", null)
            .show()
    }

    private fun refreshUI() {
        // 运行模式选择：只在打开设置页时生效，不常驻后台
        val root = Prefs.isRootMode(this)
        val selectedBg = Color.parseColor("#FF0B57D0")
        val normalBg = Color.parseColor("#FFF0F0F0")
        btnModeNormal.setBackgroundColor(if (root) normalBg else selectedBg)
        btnModeNormal.setTextColor(if (root) Color.parseColor("#FF333333") else Color.WHITE)
        btnModeRoot.setBackgroundColor(if (root) selectedBg else normalBg)
        btnModeRoot.setTextColor(if (root) Color.WHITE else Color.parseColor("#FF333333"))
        modeHint.text = when {
            root && rootBusy -> "Root 模式：正在用 su 自动重连无障碍服务…"
            root -> "Root 模式：打开本 App 时自动重连服务，无需手动进设置；需已 root 并授予 su 权限"
            else -> "普通模式：完全退出后需到系统设置重新开启无障碍服务（App 会弹窗引导）"
        }
        btnOpenAccess.text = if (root) "1. 立即重连服务（Root）" else "1. 开启无障碍服务"

        // 三态：设置里未开启 / 设置已开启但服务没在跑（崩溃、强停后系统残留 enabled 记录）/ 正常
        val state = serviceState()
        when (state) {
            ServiceState.ON -> {
                statusText.text = "无障碍服务：已开启 ✓"
                statusText.setBackgroundColor(Color.parseColor("#E8F5E9"))
            }
            ServiceState.OFF -> {
                statusText.text = "无障碍服务：未开启 ✗（点下方按钮开启）"
                statusText.setBackgroundColor(Color.parseColor("#FFEBEE"))
            }
            ServiceState.NOT_RUNNING -> {
                statusText.text = "无障碍服务：已开启但服务未运行 ✗（程序曾被强制停止，需到设置里关闭再重新开启）"
                statusText.setBackgroundColor(Color.parseColor("#FFF3E0"))
                // 刚启动时系统可能还在绑定服务，给 3 秒宽限避免误报；
                // 从设置页返回后 onResume 会再走一次，此时提示才生效。
                // Root 模式由自动重连结果专用提示接管，不重复弹窗
                if (!Prefs.isRootMode(this) && !warnedNotRunning &&
                    System.currentTimeMillis() - createdAt > 3000
                ) {
                    warnedNotRunning = true
                    android.app.AlertDialog.Builder(this)
                        .setTitle("无障碍服务需要重新开启")
                        .setMessage(
                            "程序被完全退出后，系统会停止无障碍服务，但设置里的开关记录可能还在。" +
                                "配置数据没有丢失，请到系统设置把「烧屏遮罩」关闭再重新打开，遮罩即可恢复。"
                        )
                        .setPositiveButton("去设置") { _, _ ->
                            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
                        }
                        .setNegativeButton("稍后", null)
                        .show()
                }
            }
        }

        val targets = Prefs.getTargets(this)
        targetText.text = if (targets.isEmpty()) {
            "已选应用：无（请点上方按钮勾选）"
        } else {
            "已选应用（${targets.size}）：${targets.joinToString("、") { appLabel(it) }}"
        }

        val editPkg = Prefs.getEditPkg(this)
        val info = Prefs.screenInfo(this)
        val slotName = "${if (info.isInner) "内屏" else "外屏"}·${if (info.isLand) "横屏" else "竖屏"}"

        // ===== 已设置应用栏 =====
        configRow.removeAllViews()
        if (targets.isEmpty()) {
            configRow.addView(TextView(this).apply {
                text = "（尚未选择应用，点上方按钮勾选）"
                textSize = 13f
                setTextColor(Color.GRAY)
            })
        } else {
            val configured = Prefs.getConfiguredApps(this)
            val sorted = targets.sortedBy { appLabel(it) }
            for (pkg in sorted) {
                val selected = pkg == editPkg
                val has = configured.contains(pkg) ||
                    Prefs.hasConfig(this, pkg, "inner_port") || Prefs.hasConfig(this, pkg, "inner_land") ||
                    Prefs.hasConfig(this, pkg, "outer_port") || Prefs.hasConfig(this, pkg, "outer_land")
                val b = Button(this).apply {
                    text = "${appLabel(pkg)}  " + (if (has) "✓ 已配置" else "＋ 未配置") +
                        (if (selected) "  ← 当前" else "")
                    textSize = 13f
                    isAllCaps = false
                    setBackgroundColor(
                        Color.parseColor(if (selected) "#FFD6E8FF" else "#FFF0F0F0")
                    )
                    setTextColor(Color.parseColor(if (selected) "#FF0B57D0" else "#FF333333"))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(4) }
                    setOnClickListener { selectApp(pkg) }
                }
                configRow.addView(b)
            }
        }

        // ===== 当前配置标题 =====
        val bars = Prefs.getBars(this)
        configTitle.text = if (editPkg.isEmpty()) {
            "当前配置：未选择应用"
        } else {
            "当前配置：${appLabel(editPkg)}（$slotName）\n" +
                (if (bars.isEmpty()) "暂无遮挡条 —— 全新配置，点“添加遮挡条”开始"
                else "共 ${bars.size} 条遮挡条（内屏/外屏、横屏/竖屏各自独立记忆）")
        }

        btnEdit.text = if (Prefs.isEditing(this)) "完成编辑" else "开始编辑"

        barList.removeAllViews()
        if (bars.isEmpty()) {
            barList.addView(TextView(this).apply {
                text = "（暂无遮挡条，点“添加遮挡条”）"
                textSize = 13f
                setTextColor(Color.GRAY)
            })
            return
        }
        for (bar in bars) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(6), 0, dp(6))
            }
            val info = TextView(this).apply {
                text = "遮挡条 #${bar.id}  ${bar.w}×${bar.h} @ (${bar.x},${bar.y})"
                textSize = 13f
                layoutParams = LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f
                )
            }
            val del = Button(this).apply {
                text = "删除"
                textSize = 12f
                isAllCaps = false
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            del.setOnClickListener {
                val rest = Prefs.getBars(this@MainActivity).filter { it.id != bar.id }
                persistBars(rest)
                refreshUI()
            }
            row.addView(info)
            row.addView(del)
            barList.addView(row)
        }
    }

    /**
     * 检查服务真实状态。只看 ENABLED_ACCESSIBILITY_SERVICES 会误报：程序被强制停止 /
     * 服务崩溃后，系统把服务列入 Crashed services，但设置记录可能仍在，导致 UI 显示
     * "已开启 ✓"、配置也在，实际上服务并未绑定，收不到任何窗口事件 → 遮罩不出现。
     */
    private fun serviceState(): ServiceState {
        val flat = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return ServiceState.OFF
        val enabled = flat.split(':').any {
            it.contains(packageName, ignoreCase = true) &&
                it.contains("MaskAccessibilityService", ignoreCase = true)
        }
        if (!enabled) return ServiceState.OFF
        return if (isServiceRunning()) ServiceState.ON else ServiceState.NOT_RUNNING
    }

    /** getRunningServices 对自身应用可见；检测失败时按"正常"处理，避免误报干扰用户。 */
    private fun isServiceRunning(): Boolean = try {
        val am = getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager
        @Suppress("DEPRECATION")
        am.getRunningServices(Integer.MAX_VALUE).any {
            it.service.className == MaskAccessibilityService::class.java.name
        }
    } catch (_: Exception) {
        true
    }

    private fun appLabel(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (_: Exception) {
        pkg
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
