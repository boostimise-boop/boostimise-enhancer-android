package com.boostimise.enhancer

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import org.json.JSONObject
import java.io.File
import kotlin.math.max
import kotlin.math.min

/** What this phone can give the enhancer: memory and processor cores decide how big the pieces it works on are. */
object Device {
    const val ORT_VERSION = "1.23.0"

    fun totalRamMb(ctx: Context): Int {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        val mi = ActivityManager.MemoryInfo()
        am.getMemoryInfo(mi)
        return (mi.totalMem / (1024 * 1024)).toInt()
    }

    /** Fast cores (the "big" and "prime" ones): the enhancer's threads. Falls back to half of all cores. */
    fun bigCores(): Int {
        val n = Runtime.getRuntime().availableProcessors()
        val freqs = (0 until n).mapNotNull { i ->
            try {
                File("/sys/devices/system/cpu/cpu$i/cpufreq/cpuinfo_max_freq").readText().trim().toLong()
            } catch (_: Exception) {
                null
            }
        }
        val fast = if (freqs.size == n && freqs.isNotEmpty()) {
            val top = freqs.max()
            freqs.count { it >= top * 0.7 }
        } else {
            n / 2
        }
        return fast.coerceIn(2, 6)
    }

    fun label(): String {
        val maker = Build.MANUFACTURER.replaceFirstChar { it.uppercase() }
        return if (Build.MODEL.startsWith(maker, ignoreCase = true)) Build.MODEL else "$maker ${Build.MODEL}"
    }

    /** Memory and speed plan for the engine (see engine/runtime.py and bx_mobile.start). */
    fun engineConfig(ctx: Context): JSONObject {
        val ram = totalRamMb(ctx)
        val ramGb = ram / 1024.0
        return JSONObject()
            .put("threads", bigCores())
            .put("ram_mb", ram)
            .put("budget_mb", (ram * 0.30).toInt().coerceIn(900, 2600))
            .put("tile_mb", (ram * 0.12).toInt().coerceIn(512, 1024))
            .put("device", label())
            .put("ort_version", ORT_VERSION)
            .put("max_input_mp", 40)
            .put("max_output_mp", (ramGb * 8).toInt().coerceIn(16, 64))
            .put("call_s", 6.0)
            // the face parser needs 1.3 GB for one call: phones with less than ~5.5 GB do without it
            .put("parse_mask", ram >= 5500)
    }

    /** Models (pack keys) this phone needs: the setup's steps plus the blended upscaler weights. */
    fun modelKeys(cfg: JSONObject): List<String> {
        val keys = mutableListOf("realesr-general-x4v3", "retinaface")
        if (cfg.optBoolean("parse_mask", true)) keys += "parsenet"
        keys += listOf("codeformer", "gfpgan", "realesr-general-dni")
        return keys
    }

    fun lowMemory(ctx: Context): Boolean = max(0, min(totalRamMb(ctx), 100000)) < 4000
}
