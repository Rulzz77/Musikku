package com.music.bitchord.playback.smart

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.Build
import android.os.PowerManager
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import com.music.bitchord.data.settings.AutomixPerformanceMode

/** Device conditions which determine the CPU budget for an analysis pass. */
internal data class AutomixResourceSnapshot(
    val isInBackground: Boolean = false,
    val isLowRamDevice: Boolean = false,
    val powerSave: Boolean = false,
    val batteryPercent: Int? = null,
    val isCharging: Boolean = false,
    /** Android thermal status: 0 none, 1 light, 2 moderate, 3 severe or higher. */
    val thermalStatus: Int = 0,
    val memoryClassMb: Int = 256,
)

/** Pure policy, separately testable from Android's device-service reads. */
internal object AutomixResourcePolicy {
    fun choose(requested: AutomixPerformanceMode, snapshot: AutomixResourceSnapshot): AutomixPerformanceMode {
        if (requested != AutomixPerformanceMode.AUTOMATIC) return requested

        val lowBattery = snapshot.batteryPercent?.let { it in 0..20 } == true && !snapshot.isCharging
        if (snapshot.isInBackground || snapshot.isLowRamDevice || snapshot.powerSave ||
            lowBattery || snapshot.thermalStatus >= 2
        ) return AutomixPerformanceMode.EFFICIENT

        val batteryLimited = snapshot.batteryPercent?.let { it in 0..35 } == true && !snapshot.isCharging
        if (snapshot.thermalStatus >= 1 || batteryLimited || snapshot.memoryClassMb <= 256) {
            return AutomixPerformanceMode.BALANCED
        }

        return if (snapshot.isCharging && snapshot.batteryPercent != null &&
            snapshot.batteryPercent >= 65 && snapshot.memoryClassMb >= 384
        ) AutomixPerformanceMode.PERFORMANCE else AutomixPerformanceMode.BALANCED
    }



    /**
     * Keep large analysis curves out of the heap on smaller devices. Full results
     * are persisted by AnalysisStore, so a smaller LRU trades occasional disk
     * restores for a lower steady-state memory footprint.
     */
    fun resultCacheEntries(isLowRamDevice: Boolean, memoryClassMb: Int): Int = when {
        isLowRamDevice || memoryClassMb <= 192 -> 8
        memoryClassMb <= 256 -> 16
        memoryClassMb <= 384 -> 24
        else -> 32
    }

    /** Read live signals at task start, after any time spent waiting in the queue. */
    fun resolve(context: Context, requested: AutomixPerformanceMode, observedThermalStatus: Int = 0): AutomixPerformanceMode {
        if (requested != AutomixPerformanceMode.AUTOMATIC) return requested

        val activity = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val batteryIntent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, -1) ?: -1
        val batteryPercent = if (level >= 0 && scale > 0) (level * 100 / scale).coerceIn(0, 100) else null
        val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        val power = context.getSystemService(PowerManager::class.java)
        val foreground = runCatching {
            ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        }.getOrDefault(true)
        val thermalStatus = maxOf(
            observedThermalStatus,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                runCatching { power?.currentThermalStatus ?: 0 }.getOrDefault(0)
            } else 0,
        )
        val memoryClass = activity?.memoryClass ?: 256
        return choose(
            requested,
            AutomixResourceSnapshot(
                isInBackground = !foreground,
                isLowRamDevice = activity?.isLowRamDevice == true || memoryClass <= 192,
                powerSave = power?.isPowerSaveMode == true,
                batteryPercent = batteryPercent,
                isCharging = charging,
                thermalStatus = thermalStatus,
                memoryClassMb = memoryClass,
            ),
        )
    }
}