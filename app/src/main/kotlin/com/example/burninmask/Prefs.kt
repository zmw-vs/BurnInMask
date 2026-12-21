package com.example.burninmask

import android.content.Context
import android.content.SharedPreferences

data class MaskBar(
    val id: Int,
    var x: Int,
    var y: Int,
    var w: Int,
    var h: Int,
    var color: Int
)

object Prefs {
    private const val NAME = "burninmask_prefs"
    const val KEY_BARS = "bars"
    const val KEY_TARGETS = "targets"
    const val KEY_EDITING = "editing"
    const val KEY_ENABLED = "enabled"
    const val KEY_ACTIVE_PKG = "active_pkg"
    const val KEY_EDIT_PKG = "edit_pkg"          // 设置页正在编辑配置的应用（显式指定）
    const val KEY_MODE = "mode"                  // normal=普通模式，root=Root 模式
    const val MODE_NORMAL = "normal"
    const val MODE_ROOT = "root"
    private const val KEY_LAYOUT_PREFIX = "layout_"

    private fun sp(c: Context): SharedPreferences =
        c.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    /**
     * 当前屏幕方向标识：port=竖屏, land=横屏。
     * 用窗口实际宽高判断，比 configuration.orientation 更可靠
     * （折叠机/overrideConfig 场景下 configuration 可能与实际显示不一致）。
     */
    fun orientation(c: Context): String {
        val wm = c.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager
        val dm = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getMetrics(dm)
        return if (dm.widthPixels >= dm.heightPixels) "land" else "port"
    }

    private fun serializeBars(bars: List<MaskBar>): String =
        bars.joinToString("|") { "${it.id},${it.x},${it.y},${it.w},${it.h},${it.color}" }

    private fun parseBars(raw: String): List<MaskBar> {
        if (raw.isBlank()) return emptyList()
        return raw.split("|").mapNotNull { part ->
            val p = part.split(",")
            if (p.size == 6) {
                try {
                    MaskBar(
                        p[0].toInt(), p[1].toInt(), p[2].toInt(),
                        p[3].toInt(), p[4].toInt(), p[5].toInt()
                    )
                } catch (e: NumberFormatException) {
                    null
                }
            } else null
        }
    }

    /** 当前生效的布局（工作副本） */
    fun getBars(c: Context): List<MaskBar> =
        parseBars(sp(c).getString(KEY_BARS, "") ?: "")

    fun setBars(c: Context, bars: List<MaskBar>) {
        sp(c).edit().putString(KEY_BARS, serializeBars(bars)).apply()
    }

    /**
     * 按包名+方向读取布局：竖屏、横屏各存一套，互不干扰。
     * 只做纯读取，不做坐标变换——折叠机横竖屏宽高并非简单互换，
     * 旋转坐标反而会错位。新方向首次进入由服务以当前工作布局作种子初始化。
     */
    fun getBarsFor(c: Context, pkg: String, orient: String): List<MaskBar> {
        val keyed = sp(c).getString(KEY_LAYOUT_PREFIX + pkg + "_" + orient, "") ?: ""
        if (keyed.isNotBlank()) return parseBars(keyed)
        // 兼容更早的版本：只有无方向的 layout_<pkg>，仅作为竖屏的兜底来源
        if (orient == "port") {
            val legacy = sp(c).getString(KEY_LAYOUT_PREFIX + pkg, "") ?: ""
            if (legacy.isNotBlank()) return parseBars(legacy)
        }
        return emptyList()
    }

    fun setBarsFor(c: Context, pkg: String, orient: String, bars: List<MaskBar>) {
        sp(c).edit().putString(KEY_LAYOUT_PREFIX + pkg + "_" + orient, serializeBars(bars)).apply()
    }

    /** 运行时当前布局归属的包名（由服务根据前台 App 维护） */
    fun getActivePkg(c: Context): String = sp(c).getString(KEY_ACTIVE_PKG, "") ?: ""

    fun setActivePkg(c: Context, pkg: String) {
        sp(c).edit().putString(KEY_ACTIVE_PKG, pkg).apply()
    }

    /** 设置页正在编辑哪个应用的配置（用户显式点击「已设置应用」栏选定） */
    fun getEditPkg(c: Context): String = sp(c).getString(KEY_EDIT_PKG, "") ?: ""

    fun setEditPkg(c: Context, pkg: String) {
        sp(c).edit().putString(KEY_EDIT_PKG, pkg).apply()
    }

    /**
     * 已有遮挡条配置的包名集合：扫描所有 layout_ 槽位，
     * 去掉 _port / _land 后缀还原包名，且要求槽位内容非空。
     * 用于「已设置应用」栏展示哪些应用已经存过配置。
     */
    fun getConfiguredApps(c: Context): Set<String> {
        val result = HashSet<String>()
        for ((key, value) in sp(c).all) {
            if (value !is String || value.isBlank() || !key.startsWith(KEY_LAYOUT_PREFIX)) continue
            var pkg = key.substring(KEY_LAYOUT_PREFIX.length)
            if (pkg.endsWith("_port")) pkg = pkg.removeSuffix("_port")
            else if (pkg.endsWith("_land")) pkg = pkg.removeSuffix("_land")
            if (pkg.isNotEmpty()) result.add(pkg)
        }
        return result
    }

    /** 指定应用 + 方向是否已有配置（用于区分「已设置」与「全新配置」） */
    fun hasConfig(c: Context, pkg: String, orient: String): Boolean {
        val v = sp(c).getString(KEY_LAYOUT_PREFIX + pkg + "_" + orient, "") ?: ""
        return v.isNotBlank()
    }

    /** 清空指定应用的所有方向配置（重新开始） */
    fun clearConfig(c: Context, pkg: String) {
        sp(c).edit()
            .remove(KEY_LAYOUT_PREFIX + pkg + "_port")
            .remove(KEY_LAYOUT_PREFIX + pkg + "_land")
            .remove(KEY_LAYOUT_PREFIX + pkg)
            .apply()
    }

    fun getTargets(c: Context): Set<String> {
        val saved = sp(c).getStringSet(KEY_TARGETS, emptySet<String>())
        return saved ?: emptySet()
    }

    fun setTargets(c: Context, targets: Set<String>) {
        sp(c).edit().putStringSet(KEY_TARGETS, HashSet(targets)).apply()
    }

    fun isEditing(c: Context): Boolean = sp(c).getBoolean(KEY_EDITING, false)

    fun setEditing(c: Context, value: Boolean) {
        sp(c).edit().putBoolean(KEY_EDITING, value).apply()
    }

    /** 运行模式：normal=不申请 root，root=打开 App 时用 su 自动重连无障碍服务 */
    fun getMode(c: Context): String = sp(c).getString(KEY_MODE, MODE_NORMAL) ?: MODE_NORMAL

    fun setMode(c: Context, value: String) {
        sp(c).edit().putString(KEY_MODE, if (value == MODE_ROOT) MODE_ROOT else MODE_NORMAL).apply()
    }

    fun isRootMode(c: Context): Boolean = getMode(c) == MODE_ROOT

    fun isEnabled(c: Context): Boolean = sp(c).getBoolean(KEY_ENABLED, true)

    fun setEnabled(c: Context, value: Boolean) {
        sp(c).edit().putBoolean(KEY_ENABLED, value).apply()
    }

    fun register(c: Context, listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        sp(c).registerOnSharedPreferenceChangeListener(listener)
    }

    fun unregister(c: Context, listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        sp(c).unregisterOnSharedPreferenceChangeListener(listener)
    }
}
