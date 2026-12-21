package com.example.burninmask

import android.content.Context
import android.provider.Settings

/**
 * Root 模式专用：用 su 把本应用的无障碍服务写回 secure settings，
 * 让系统重新绑定服务，从而免去「完全退出后手动到设置里关一次再开」。
 *
 * 设计约束（与极致省电目标一致）：
 * - 只在用户打开设置页、且检测到服务未运行时执行一次；
 * - 无常驻守护进程、无轮询、无 Handler 定时器；
 * - 写回时保留系统里其他已启用的无障碍服务，绝不覆盖整串设置。
 */
object RootBridge {

    const val FLAT = "com.example.burninmask/com.example.burninmask.MaskAccessibilityService"

    /** 探测 root 是否可用（su 授权弹窗未确认时会超时失败） */
    fun rootAvailable(): Boolean = su("id")

    /**
     * 重连服务：若开关里已有本服务，先移除再写回（toggle 才能触发系统重新绑定）；
     * 若没有则直接追加。返回 su 命令是否全部执行成功。
     */
    fun reconnect(c: Context): Boolean {
        val entries = currentFlat(c).split(':').filter { it.isNotBlank() }.toMutableList()
        val has = entries.any { isOurs(it) }
        val others = entries.filterNot { isOurs(it) }

        if (has && !putSecure(others.joinToString(":"))) return false
        return putSecure((others + FLAT).joinToString(":"))
    }

    private fun putSecure(value: String): Boolean =
        su("settings put secure enabled_accessibility_services '" + safe(value) + "'")

    private fun currentFlat(c: Context): String =
        Settings.Secure.getString(
            c.contentResolver,
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
        ) ?: ""

    private fun isOurs(s: String): Boolean =
        s.contains("com.example.burninmask", true) &&
            s.contains("MaskAccessibilityService", true)

    /** 只允许 component 扁平格式可能出现的字符，杜绝 shell 注入 */
    private fun safe(s: String): String =
        s.filter { it.isLetterOrDigit() || it == '/' || it == '.' || it == '_' || it == ':' || it == '-' }

    /**
     * 执行一条 su 命令。 draining stdout/stderr 避免缓冲区写满卡死；
     * 8 秒看门狗防止 su 授权弹窗一直不确认时阻塞调用线程。
     */
    private fun su(cmd: String): Boolean {
        var proc: Process? = null
        return try {
            proc = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
            val p = proc
            val watchdog = Thread {
                try {
                    Thread.sleep(8000)
                    p.destroy()
                } catch (_: Exception) {
                }
            }
            watchdog.isDaemon = true
            watchdog.start()

            val out = p.inputStream.bufferedReader()
            val err = p.errorStream.bufferedReader()
            val drain = Thread {
                try {
                    out.use { it.readText() }
                    err.use { it.readText() }
                } catch (_: Exception) {
                }
            }
            drain.isDaemon = true
            drain.start()

            p.waitFor() == 0
        } catch (_: Exception) {
            false
        } finally {
            proc?.destroy()
        }
    }
}
