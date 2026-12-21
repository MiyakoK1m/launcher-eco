package kz.minimal.launcher

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import kotlin.math.abs
import kotlin.math.roundToInt

/** Строка о зарядке для AOD и экрана блокировки: процент, тип, мощность, время до полной. */
object Charging {

    /** null — телефон не заряжается. */
    fun info(c: Context): String? {
        val st = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return null
        val plugged = st.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0)
        if (plugged == 0) return null
        val status = st.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val bm = c.getSystemService(BatteryManager::class.java)
        val pct = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        if (status == BatteryManager.BATTERY_STATUS_FULL || pct >= 100) return "⚡ 100% · заряжен"

        // мощность: ток (мкА) × напряжение (мВ). У Samsung ток иногда в мА — нормализуем.
        var currentUa = abs(bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW).toLong())
        if (currentUa in 1..20_000) currentUa *= 1000
        val voltageMv = st.getIntExtra(BatteryManager.EXTRA_VOLTAGE, 0)
        val watts = if (currentUa > 0 && voltageMv > 0) currentUa / 1e6 * voltageMv / 1e3 else 0.0

        val type = when {
            plugged == BatteryManager.BATTERY_PLUGGED_WIRELESS ->
                if (watts >= 10) "быстрая беспроводная" else "беспроводная"
            watts >= 30 -> "сверхбыстрая 2.0"
            watts >= 18 -> "сверхбыстрая"
            watts >= 10 -> "быстрая"
            plugged == BatteryManager.BATTERY_PLUGGED_USB -> "от USB"
            else -> "обычная"
        }
        val w = if (watts >= 1) " ≈ ${watts.roundToInt()} Вт" else ""

        val left = try { bm.computeChargeTimeRemaining() } catch (_: Exception) { -1L }
        val eta = if (left > 60_000) " · до полной ~${formatUsage(left)}" else ""
        return "⚡ $pct% · $type$w$eta"
    }
}
