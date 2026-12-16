package com.boostimise.enhancer

import android.app.Application
import com.boostimise.enhancer.core.OrtBridge
import com.boostimise.enhancer.core.parseObject
import com.chaquo.python.PyObject
import com.chaquo.python.Python
import com.chaquo.python.android.AndroidPlatform
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * The enhancer engine (Python, run by Chaquopy: app/src/main/python) as Kotlin functions. Its model calls go
 * through [OrtBridge] to ONNX Runtime. Long calls (start, preparing a model, analysing, submitting) take turns on
 * one thread; quick ones (the state of jobs, cancel) do not wait for them.
 */
class EngineHost(private val app: Application) {
    val bridge by lazy { OrtBridge() }                       // loads ONNX Runtime when the engine starts
    val root = File(app.filesDir, "engine")
    private val heavy: CoroutineDispatcher = Executors.newSingleThreadExecutor { r ->
        Thread(null, r, "engine-calls", 16L * 1024 * 1024).apply { isDaemon = true }
    }.asCoroutineDispatcher()
    @Volatile private var mod: PyObject? = null
    @Volatile var started = false
        private set

    private fun module(): PyObject {
        mod?.let { return it }
        if (!Python.isStarted()) Python.start(AndroidPlatform(app))
        return Python.getInstance().getModule("bx_mobile").also { mod = it }
    }

    private fun obj(text: String?): JSONObject = parseObject(text ?: "") ?: JSONObject().put("error", JSONObject().put("code", "bad_answer").put("message", "The enhancer gave an unreadable answer."))

    private fun call(fn: String, vararg args: Any?): String = module().callAttr(fn, *args).toString()

    /** Starts (or re-uses) the engine over the model files in ``modelsDir``. Returns the health JSON. */
    suspend fun start(modelsDir: File, cfg: JSONObject): JSONObject = withContext(heavy) {
        try {
            val h = obj(call("start", bridge, root.path, modelsDir.path, cfg.toString()))
            started = h.optString("status") == "ok"
            h
        } catch (e: Throwable) {
            JSONObject().put("status", "unavailable").put("reason", "${e.javaClass.simpleName}: ${e.message}")
        }
    }

    suspend fun prepare(step: Int): JSONObject = withContext(heavy) {
        try {
            obj(call("prepare", step))
        } catch (e: Throwable) {
            JSONObject().put("ok", false).put("error", "${e.javaClass.simpleName}: ${e.message}")
        }
    }

    suspend fun analyze(path: String, scale: Int): JSONObject = withContext(heavy) {
        try {
            obj(call("analyze", path, scale))
        } catch (e: Throwable) {
            JSONObject().put("error", JSONObject().put("code", "analysis_failed").put("message", e.message ?: "analysis failed"))
        }
    }

    suspend fun submit(path: String, name: String, params: String): JSONObject = withContext(heavy) {
        try {
            obj(call("submit", path, name, params))
        } catch (e: Throwable) {
            JSONObject().put("error", JSONObject().put("code", "submit_failed").put("message", e.message ?: "submit failed"))
        }
    }

    suspend fun jobs(ids: List<String>): JSONObject = withContext(Dispatchers.IO) { obj(call("jobs", ids.joinToString(","))) }

    suspend fun cancel(id: String) = withContext(Dispatchers.IO) { runCatching { call("cancel", id) } }

    suspend fun delete(id: String) = withContext(Dispatchers.IO) { runCatching { call("delete", id) } }

    /** Path of a finished job's result: "jpg", "png" or "preview" ("" when it is not there). */
    suspend fun resultFile(id: String, kind: String): String = withContext(Dispatchers.IO) { runCatching { call("result_file", id, kind) }.getOrDefault("") }

    /** Waits until the PNG of a finished job has been written. */
    suspend fun waitPng(id: String, seconds: Int = 180): Boolean = withContext(Dispatchers.IO) {
        runCatching { module().callAttr("wait_png", id, seconds).toBoolean() }.getOrDefault(false)
    }

    suspend fun health(): JSONObject = withContext(Dispatchers.IO) { runCatching { obj(call("health")) }.getOrDefault(JSONObject()) }

    suspend fun unload() = withContext(Dispatchers.IO) { runCatching { call("unload") } }

    suspend fun details(): JSONObject = withContext(Dispatchers.IO) { runCatching { obj(call("details")) }.getOrDefault(JSONObject()) }

    suspend fun logTail(maxChars: Int = 6000): String = withContext(Dispatchers.IO) { runCatching { call("log_tail", maxChars) }.getOrDefault("") }

    suspend fun ping(): String = withContext(Dispatchers.IO) { runCatching { call("ping") }.getOrElse { "${it.javaClass.simpleName}: ${it.message}" } }
}
