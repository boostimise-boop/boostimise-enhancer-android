package com.boostimise.enhancer

import android.app.Application
import com.boostimise.enhancer.core.EnhanceApi
import com.boostimise.enhancer.core.HttpError
import com.boostimise.enhancer.core.arrOrNull
import com.boostimise.enhancer.core.objOrNull
import com.boostimise.enhancer.core.str
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

/**
 * The enhancement server as the queue and the screens use it: the calls of [EnhanceApi] off the main thread, errors
 * as {"error": {"code", "message"}}, and the finished pictures kept in the cache once fetched. ``down`` is told when
 * a request gets no answer.
 */
class ServerEngine(app: Application, val api: EnhanceApi, private val base: () -> String, private val down: (String) -> Unit) {
    private val results = File(app.cacheDir, "results")

    private fun error(code: String, message: String) =
        JSONObject().put("error", JSONObject().put("code", code).put("message", message))

    private suspend fun answer(fallback: String, call: () -> JSONObject): JSONObject = withContext(Dispatchers.IO) {
        try {
            call()
        } catch (e: HttpError) {
            if (e.status == 0 || e.code == "unreachable") {      // lost on the way: wait until it answers again
                down("${e.status} ${e.message}")
                error("engine_starting", "Connecting to the server again.")
            } else {
                error(e.code, e.message)
            }
        } catch (e: Exception) {
            error(fallback, e.message ?: e.javaClass.simpleName)
        }
    }

    suspend fun analyze(path: String, scale: Int): JSONObject = answer("analysis_failed") { api.analyze(base(), File(path), scale) }

    suspend fun submit(path: String, name: String, params: JSONObject): JSONObject =
        answer("submit_failed") { api.submit(base(), File(path), name, params) }

    suspend fun jobs(ids: List<String>): JSONObject = answer("jobs_failed") {
        val r = api.jobs(base(), ids)
        r.arrOrNull("jobs")?.let { jobs -> for (i in 0 until jobs.length()) jobs.getJSONObject(i).let { noteDone(it) } }
        r
    }

    private fun noteDone(job: JSONObject) {
        if (job.str("status") == "failed" && job.objOrNull("error")?.str("code") == "gpu_unavailable") down("a job could not be processed")
    }

    /** Cancels a running job, or deletes a finished one on the server and here (best effort). */
    suspend fun delete(id: String) = withContext(Dispatchers.IO) {
        File(results, id).deleteRecursively()
        runCatching { api.delete(base(), id) }
        Unit
    }

    /** A finished job's "jpg", "png" or "preview" picture as a file here, fetched the first time (null: the server
     *  no longer has it, or can't be reached). */
    suspend fun resultFile(id: String, kind: String): File? = withContext(Dispatchers.IO) {
        val file = File(results, "$id/$kind.${if (kind == "png") "png" else "jpg"}")
        if (file.length() > 0) return@withContext file
        runCatching { api.download(base(), id, kind, file) }.getOrNull()
    }

    fun clearOld() {
        results.deleteRecursively()
    }
}
