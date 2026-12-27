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
    private const val KEY_SIZE_PREFIX = "size_"       // 各槽位记录过的屏幕像素尺寸
    private const val KEY_SLOT_VERSION = "slot_v4"   // 四槽位迁移标记
    private const val SLOT_VERSION = 4

    private fun sp(c: Context): SharedPreferences =
        c.getSharedPreferences(NAME, Context.MODE_PRIVATE)

    /** 当前屏幕信息：尺寸、密度、内外屏与横竖屏槽位。一次读取，供服务与设置页共用。 */
    data class ScreenInfo(val w: Int, val h: Int, val density: Int, val slot: String) {
        val isInner: Boolean get() = slot.startsWith("inner")
        val isLand: Boolean get() = slot.endsWith("_land")
    }

    /**
     * 槽位 = 内屏/外屏 + 横屏/竖屏，例如 inner_port、outer_land。
     * 用最小宽度 dp 区分内外屏（600dp 是 Android 平板/折叠大屏的常规分界）：
     * 外屏 1080x2520 @420dpi ≈ 411dp，内屏 2160x1584 @320dpi ≈ 792dp。
     * 不读 configuration.orientation，折叠/旋转时以实际宽高为准。
     */
    fun screenInfo(c: Context): ScreenInfo {
        val wm = c.getSystemService(Context.WINDOW_SERVICE) as android.view.WindowManager
        val dm = android.util.DisplayMetrics()
        @Suppress("DEPRECATION")
        wm.defaultDisplay.getMetrics(dm)
        val shortDp = minOf(dm.widthPixels, dm.heightPixels) * 160f / dm.densityDpi
        val screen = if (shortDp >= 600f) "inner" else "outer"
        val orient = if (dm.widthPixels >= dm.heightPixels) "land" else "port"
        return ScreenInfo(dm.widthPixels, dm.heightPixels, dm.densityDpi, "${screen}_${orient}")
    }

    fun slot(c: Context): String = screenInfo(c).slot

    /**
     * 升级到四槽位时执行一次：旧 _port/_land 与无方向 key 归内屏，
     * 跳过已带内外屏前缀的键，清理误写的外屏槽位和工作副本。
     */
    fun migrateIfNeeded(c: Context) {
        val sp = sp(c)
        val old = sp.getInt(KEY_SLOT_VERSION, 0)
        if (old == SLOT_VERSION) return
        val edit = sp.edit()
        val entries = sp.all
        val claimed = HashSet<String>()

        // 还原 v3 误生成的 _inner_inner_* 键
        if (old < 4) {
            for ((key, value) in entries) {
                if (value !is String || value.isBlank() || !key.startsWith(KEY_LAYOUT_PREFIX)) continue
                if (!key.substring(KEY_LAYOUT_PREFIX.length).contains("_inner_inner_")) continue
                val clean = key.replace("_inner_inner_", "_inner_")
                if (sp.getString(clean, "").isNullOrBlank()) {
                    edit.putString(clean, value)
                    claimed.add(clean)
                }
                edit.remove(key)
            }
        }

        // 旧 _port/_land 归内屏，已带内外屏前缀的不再处理
        for ((key, value) in entries) {
            if (value !is String || value.isBlank() || !key.startsWith(KEY_LAYOUT_PREFIX)) continue
            val rest = key.substring(KEY_LAYOUT_PREFIX.length)
            if (rest.contains("_inner_") || rest.contains("_outer_")) continue
            val legacyOrient = when {
                rest.endsWith("_port") -> "_port"
                rest.endsWith("_land") -> "_land"
                else -> continue
            }
            val target = KEY_LAYOUT_PREFIX + rest.removeSuffix(legacyOrient) +
                if (legacyOrient == "_port") "_inner_port" else "_inner_land"
            if (!claimed.contains(target) && sp.getString(target, "").isNullOrBlank()) {
                edit.putString(target, value)
                claimed.add(target)
            }
            edit.remove(key)
        }
        if (old < 3) {
            for ((key, value) in entries) {
                if (value !is String || value.isBlank() || !key.startsWith(KEY_LAYOUT_PREFIX)) continue
                val rest = key.substring(KEY_LAYOUT_PREFIX.length)
                if (rest.endsWith("_port") || rest.endsWith("_land") ||
                    rest.contains("_inner_") || rest.contains("_outer_")
                ) continue
                val target = KEY_LAYOUT_PREFIX + rest + "_inner_port"
                if (!claimed.contains(target) && sp.getString(target, "").isNullOrBlank()) {
                    edit.putString(target, value)
                    claimed.add(target)
                }
                edit.remove(key)
            }
            for (key in entries.keys) {
                if (key.startsWith(KEY_LAYOUT_PREFIX) &&
                    key.substring(KEY_LAYOUT_PREFIX.length).contains("_outer_")
                ) edit.remove(key)
            }
        }
        edit.remove(KEY_BARS)
        edit.putInt(KEY_SLOT_VERSION, SLOT_VERSION)
        edit.apply()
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
     * 按「包名 + 内外屏 + 横竖屏」读取布局，四套互不干扰。
     * 旧版无内外屏前缀的 _port / _land 归入内屏，升级配置不丢。
     * 只做纯读取，不做坐标变换；新槽位首次进入由服务按需要生成种子。
     */
    private fun rawFor(c: Context, pkg: String, slot: String): String {
        val cur = sp(c).getString(KEY_LAYOUT_PREFIX + pkg + "_" + slot, "") ?: ""
        if (cur.isNotBlank()) return cur
        if (slot.startsWith("inner_")) {
            val legacy = sp(c).getString(KEY_LAYOUT_PREFIX + pkg + "_" + slot.removePrefix("inner_"), "") ?: ""
            if (legacy.isNotBlank()) return legacy
        }
        // 最早的无方向旧 key 只属于内屏，外屏绝不回退
        if (slot == "inner_port") {
            return sp(c).getString(KEY_LAYOUT_PREFIX + pkg, "") ?: ""
        }
        return ""
    }

    fun getBarsFor(c: Context, pkg: String, slot: String): List<MaskBar> =
        parseBars(rawFor(c, pkg, slot))

    fun setBarsFor(c: Context, pkg: String, slot: String, bars: List<MaskBar>) {
        sp(c).edit().putString(KEY_LAYOUT_PREFIX + pkg + "_" + slot, serializeBars(bars)).apply()
    }

    /** 该槽位是否写过（区分「从未配置」与「用户主动清空」） */
    fun hasSlotKey(c: Context, pkg: String, slot: String): Boolean =
        sp(c).contains(KEY_LAYOUT_PREFIX + pkg + "_" + slot)

    /** 记录槽位对应的屏幕像素尺寸，仅在加载布局且尺寸变化时写一次 */
    fun setScreenSize(c: Context, slot: String, w: Int, h: Int) {
        sp(c).edit().putString(KEY_SIZE_PREFIX + slot, "$w,$h").apply()
    }

    fun getScreenSize(c: Context, slot: String): Pair<Int, Int>? {
        val p = (sp(c).getString(KEY_SIZE_PREFIX + slot, "") ?: "").split(",")
        if (p.size != 2) return null
        return try {
            p[0].toInt() to p[1].toInt()
        } catch (e: NumberFormatException) {
            null
        }
    }

    /** 记录当前槽位及同屏另一方向的尺寸，尺寸没变则不写磁盘。 */
    fun recordScreenSize(c: Context, slot: String, info: ScreenInfo) {
        val alternate = slot.substringBefore('_') + "_" + if (info.isLand) "port" else "land"
        if (getScreenSize(c, slot) != info.w to info.h) setScreenSize(c, slot, info.w, info.h)
        if (getScreenSize(c, alternate) != info.h to info.w) {
            setScreenSize(c, alternate, info.h, info.w)
        }
    }

    /**
     * 跨内外屏首次进入空槽位时，从另一块屏的已保存布局按比例缩放出起点。
     * 只做纯本地计算与读取，不做坐标复用，避免折叠后整体错位。
     */
    fun seedFromOtherScreen(c: Context, pkg: String, slot: String, info: ScreenInfo): List<MaskBar> {
        val prefix = if (info.isInner) "outer_" else "inner_"
        val orient = slot.substringAfter('_')
        for (otherSlot in arrayOf(prefix + orient, prefix + "port", prefix + "land")) {
            val src = getBarsFor(c, pkg, otherSlot)
            if (src.isEmpty()) continue
            val otherSize = getScreenSize(c, otherSlot) ?: continue
            return scaleBars(src, otherSize.first, otherSize.second, info.w, info.h)
        }
        return emptyList()
    }

    private fun scaleBars(bars: List<MaskBar>, oldW: Int, oldH: Int, newW: Int, newH: Int): List<MaskBar> {
        val sx = newW.toFloat() / oldW
        val sy = newH.toFloat() / oldH
        return bars.map { b ->
            b.copy(
                x = (b.x * sx).toInt().coerceIn(0, newW - 1),
                y = (b.y * sy).toInt().coerceIn(0, newH - 1),
                w = (b.w * sx).toInt().coerceIn(1, newW),
                h = (b.h * sy).toInt().coerceIn(1, newH)
            )
        }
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
     * 去掉内外屏与横竖屏后缀还原包名，且要求槽位内容非空。
     * 用于「已设置应用」栏展示哪些应用已经存过配置。
     */
    fun getConfiguredApps(c: Context): Set<String> {
        val result = HashSet<String>()
        val suffixes = arrayOf(
            "_inner_port", "_inner_land", "_outer_port", "_outer_land", "_port", "_land"
        )
        for ((key, value) in sp(c).all) {
            if (value !is String || value.isBlank() || !key.startsWith(KEY_LAYOUT_PREFIX)) continue
            var pkg = key.substring(KEY_LAYOUT_PREFIX.length)
            for (s in suffixes) {
                if (pkg.endsWith(s)) {
                    pkg = pkg.removeSuffix(s)
                    break
                }
            }
            if (pkg.isNotEmpty()) result.add(pkg)
        }
        return result
    }

    /** 指定应用 + 槽位是否已有配置（用于区分「已设置」与「全新配置」） */
    fun hasConfig(c: Context, pkg: String, slot: String): Boolean =
        rawFor(c, pkg, slot).isNotBlank()

    /** 清空指定应用的所有内外屏 / 横竖屏配置（重新开始） */
    fun clearConfig(c: Context, pkg: String) {
        val edit = sp(c).edit()
        for (slot in arrayOf("inner_port", "inner_land", "outer_port", "outer_land", "port", "land")) {
            edit.remove(KEY_LAYOUT_PREFIX + pkg + "_" + slot)
        }
        edit.remove(KEY_LAYOUT_PREFIX + pkg).apply()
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
