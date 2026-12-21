package com.example.burninmask

import android.app.Activity
import android.content.pm.ApplicationInfo
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** 勾选需要遮挡的应用（支持按应用名/包名搜索），勾选结果实时写入 SharedPreferences。 */
class AppListActivity : Activity() {

    private data class AppEntry(val pkg: String, val label: String)

    private lateinit var listRoot: LinearLayout
    private lateinit var countText: TextView
    private var apps: List<AppEntry> = emptyList()
    private val selected = HashSet<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "选择要监控的应用"

        selected.addAll(Prefs.getTargets(this))

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(16))
        }

        val search = EditText(this).apply {
            hint = "搜索应用名或包名"
            textSize = 15f
            isSingleLine = true
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        root.addView(search)

        countText = TextView(this).apply {
            textSize = 13f
            setPadding(0, dp(8), 0, dp(4))
        }
        root.addView(countText)

        listRoot = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0, 1f
            )
        }
        scroll.addView(
            listRoot,
            ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
        root.addView(scroll)
        setContentView(root)

        val pm = packageManager
        apps = pm.getInstalledApplications(0)
            .filter { it.flags and ApplicationInfo.FLAG_SYSTEM == 0 }
            .map { AppEntry(it.packageName, it.loadLabel(pm).toString()) }
            .sortedBy { it.label }

        if (apps.isEmpty()) {
            Toast.makeText(this, "未读取到已安装应用，请检查权限", Toast.LENGTH_LONG).show()
        }

        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                renderList(s?.toString()?.trim().orEmpty())
            }
        })
        renderList("")
    }

    /** 按查询词重建可见列表；勾选状态始终从 selected 集合读取，不受过滤影响 */
    private fun renderList(query: String) {
        listRoot.removeAllViews()
        val shown = if (query.isEmpty()) apps else apps.filter {
            it.label.contains(query, true) || it.pkg.contains(query, true)
        }
        countText.text = if (query.isEmpty()) {
            "共 ${apps.size} 个应用，已选 ${selected.size} 个"
        } else {
            "找到 ${shown.size} 个结果，已选 ${selected.size} 个"
        }
        if (shown.isEmpty()) {
            listRoot.addView(TextView(this).apply {
                text = "没有匹配的应用"
                textSize = 13f
            })
            return
        }
        for (app in shown) {
            val cb = CheckBox(this).apply {
                text = "${app.label}  (${app.pkg})"
                textSize = 13f
                isChecked = selected.contains(app.pkg)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            cb.setOnCheckedChangeListener { _, checked ->
                if (checked) {
                    selected.add(app.pkg)
                    // 勾选新应用即把它设为编辑目标，配合 MainActivity 得到"全新配置"
                    Prefs.setEditPkg(this@AppListActivity, app.pkg)
                } else {
                    selected.remove(app.pkg)
                    if (Prefs.getEditPkg(this@AppListActivity) == app.pkg) {
                        Prefs.setEditPkg(this@AppListActivity, selected.firstOrNull() ?: "")
                    }
                }
                Prefs.setTargets(this@AppListActivity, selected)
                countText.text = if (query.isEmpty()) {
                    "共 ${apps.size} 个应用，已选 ${selected.size} 个"
                } else {
                    "找到 ${shown.size} 个结果，已选 ${selected.size} 个"
                }
            }
            listRoot.addView(cb)
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()
}
