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

    private var baseRgb = Color.parseColor("#000000")
    private var alpha = 255

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        statusText = findViewById(R.id.statusText)
        targetText = findViewById(R.id.targetText)
        configTitle = findViewById(R.id.configTitle)
        configRow = findViewById(R.id.configRow)
        alphaText = findViewById(R.id.alphaText)
        alphaSeek = findViewById(R.id.alphaSeek)
        colorRow = findViewById(R.id.colorRow)
        barList = findViewById(R.id.barList)
        btnEdit = findViewById(R.id.btnEdit)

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
            Prefs.setBars(this, Prefs.getBarsFor(this, pkg, Prefs.orientation(this)))
        }
    }

    /** 切换到某个应用的配置：设置编辑目标 + 加载其布局（新应用则清空 = 全新配置） */
    private fun selectApp(pkg: String) {
        Prefs.setEditPkg(this, pkg)
        val orient = Prefs.orientation(this)
        val saved = Prefs.getBarsFor(this, pkg, orient)
        Prefs.setBars(this, saved)
        // 服务通过 edit_pkg 的 pref 回调同步加载，无需额外通知
        refreshUI()
        val name = appLabel(pkg)
        if (Prefs.hasConfig(this, pkg, orient)) {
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
            Prefs.setBarsFor(this, pkg, Prefs.orientation(this), bars)
        }
    }

    private fun applyStyle() {
        val color = (alpha shl 24) or (baseRgb and 0x00FFFFFF)
        val bars = Prefs.getBars(this).map { it.copy(color = color) }
        persistBars(bars)
    }

    private fun setupButtons() {
        findViewById<Button>(R.id.btnOpenAccess).setOnClickListener {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        }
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

    private fun refreshUI() {
        val on = isServiceOn()
        statusText.text = if (on) {
            "无障碍服务：已开启 ✓"
        } else {
            "无障碍服务：未开启 ✗（点下方按钮开启）"
        }
        statusText.setBackgroundColor(
            Color.parseColor(if (on) "#E8F5E9" else "#FFEBEE")
        )

        val targets = Prefs.getTargets(this)
        targetText.text = if (targets.isEmpty()) {
            "已选应用：无（请点上方按钮勾选）"
        } else {
            "已选应用（${targets.size}）：${targets.joinToString("、") { appLabel(it) }}"
        }

        val editPkg = Prefs.getEditPkg(this)
        val orient = Prefs.orientation(this)
        val orientName = if (orient == "land") "横屏" else "竖屏"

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
                    Prefs.hasConfig(this, pkg, "port") || Prefs.hasConfig(this, pkg, "land")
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
            "当前配置：${appLabel(editPkg)}（$orientName）\n" +
                (if (bars.isEmpty()) "暂无遮挡条 —— 全新配置，点“添加遮挡条”开始"
                else "共 ${bars.size} 条遮挡条（横屏/竖屏各自独立记忆）")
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

    private fun isServiceOn(): Boolean {
        val flat = Settings.Secure.getString(
            contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: return false
        return flat.split(':').any {
            it.contains(packageName, ignoreCase = true) &&
                it.contains("MaskAccessibilityService", ignoreCase = true)
        }
    }

    private fun appLabel(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (_: Exception) {
        pkg
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
