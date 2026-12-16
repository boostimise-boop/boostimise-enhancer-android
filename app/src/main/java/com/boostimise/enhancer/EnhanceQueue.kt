package com.boostimise.enhancer

import android.net.Uri
import android.os.SystemClock
import androidx.compose.ui.graphics.ImageBitmap
import com.boostimise.enhancer.core.intOrNull
import com.boostimise.enhancer.core.objOrNull
import com.boostimise.enhancer.core.objects
import com.boostimise.enhancer.core.str
import com.boostimise.enhancer.core.arrOrNull
import com.boostimise.enhancer.core.doubleOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONObject
import java.io.File
import java.util.UUID

const val MAX_RETRIES = 3        // a photo the enhancer could not finish goes back in line this often
const val MAX_ACTIVE = 2         // photos handed to the engine at once (1 working + 1 waiting keeps it busy)
const val POLL_MS = 600L
private val RETRY_CODES = setOf("gpu_unavailable", "gpu_out_of_memory", "out_of_memory", "missing_weights",
    "processing_failed", "insufficient_disk_space", "io_error", "timeout")

sealed interface AnalysisState {
    data object Loading : AnalysisState
    data class Done(val analysis: Analysis) : AnalysisState
    data object Failed : AnalysisState
}

/**
 * The multi-photo queue (the Windows app's tools/photo_enhancer/queue.py): added photos stay "idle" until the user
 * presses Enhance; then they are handed to the engine a couple at a time, every active job is polled with one call,
 * and each photo can be removed or enhanced again on its own. Each enhancement is first taken from the account's
 * daily quota and its outcome reported. All of it runs on the main thread; the slow parts are suspend calls.
 */
class EnhanceQueue(
    private val engine: EngineHost,
    private val account: AccountRepo,
    private val photos: Photos,
    private val pack: PackManager,
    private val bus: UiBus,
    private val scope: CoroutineScope,
) {
    private val _items = MutableStateFlow<List<QueueItem>>(emptyList())
    val items: StateFlow<List<QueueItem>> = _items
    private val _thumbs = MutableStateFlow<Map<String, ImageBitmap>>(emptyMap())
    val thumbs: StateFlow<Map<String, ImageBitmap>> = _thumbs
    private val _analyses = MutableStateFlow<Map<String, AnalysisState>>(emptyMap())
    val analyses: StateFlow<Map<String, AnalysisState>> = _analyses
    private val _selectedId = MutableStateFlow<String?>(null)
    val selectedId: StateFlow<String?> = _selectedId
    private val _settings = MutableStateFlow(EnhanceSettings())
    val settings: StateFlow<EnhanceSettings> = _settings
    private val _applyAll = MutableStateFlow(false)
    val applyAll: StateFlow<Boolean> = _applyAll

    private var cooldownUntil = 0L
    private var batchAnnounced = true
    private var polling = false
    private var failures = 0
    private var toldProblem = ""
    private var pumpJob: Job? = null
    private val analysisLock = Mutex()

    init {
        scope.launch {
            pack.state.collect { st ->
                if (st is SetupState.Ready) {
                    selected()?.let { if (!it.status.isFinished) ensureAnalysis(it, _settings.value.scale) }
                }
                pump()
            }
        }
    }

    private val ready: Boolean get() = pack.state.value is SetupState.Ready

    // ---------------------------------------------------------------------------------------- lookup
    fun get(id: String): QueueItem? = _items.value.firstOrNull { it.id == id }

    fun selected(): QueueItem? {
        val id = _selectedId.value
        return (id?.let { get(it) }) ?: _items.value.firstOrNull()
    }

    private fun patch(id: String, f: (QueueItem) -> QueueItem) {
        _items.update { list -> list.map { if (it.id == id) f(it).let { n -> n.copy(tick = n.tick + 1) } else it } }
    }

    fun activeCount(): Int = _items.value.count { it.status.isActive }

    // ----------------------------------------------------------------------------------- settings / selection
    fun setSettings(s: EnhanceSettings) {
        val scaleChanged = s.scale != _settings.value.scale
        _settings.value = s
        if (scaleChanged) selected()?.let { if (!it.status.isFinished) ensureAnalysis(it, s.scale) }   // face decisions depend on output size
    }

    fun setApplyAll(on: Boolean) {
        _applyAll.value = on
    }

    fun select(id: String) {
        _selectedId.value = id
        get(id)?.let { if (!it.status.isFinished) ensureAnalysis(it, _settings.value.scale) }
    }

    /** The analysis shown for a photo (fetched once per photo and output scale). */
    fun ensureAnalysis(item: QueueItem, scale: Int) {
        val key = "${item.id}:$scale"
        if (_analyses.value.containsKey(key) || !ready) return            // analysed once the enhancer is ready
        _analyses.update { it + (key to AnalysisState.Loading) }
        scope.launch {
            analysisLock.withLock {
                // don't compete with a running enhancement for the processor
                while (activeCount() > 0 && get(item.id) != null) delay(1000)
                if (get(item.id) == null) {
                    _analyses.update { it - key }
                    return@withLock
                }
                val r = engine.analyze(item.file, scale)
                _analyses.update { it + (key to if (r.has("error")) AnalysisState.Failed else AnalysisState.Done(Analysis(r))) }
            }
        }
    }

    // --------------------------------------------------------------------------------------- photos in
    /** Adds picked photos (idle until Enhance is pressed). */
    suspend fun addUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        var todo = uris
        // don't accept more photos than the daily quota can still enhance: photos already in the queue that
        // haven't used a credit yet (idle / waiting / failed / cancelled) count against it
        val remaining = account.ui.value.quota?.remaining
        if (remaining != null) {
            val unreserved = _items.value.count { it.status == ItemStatus.IDLE || it.status == ItemStatus.WAITING || it.status == ItemStatus.FAILED || it.status == ItemStatus.CANCELLED }
            val slots = maxOf(0, remaining - unreserved)
            if (slots == 0) {
                bus.showLimit("limit")
                return
            }
            if (todo.size > slots) {
                val skipped = todo.size - slots
                todo = todo.take(slots)
                bus.toast(ToastKind.WARNING, "Only $slots more ${plural(slots, "photo")} can be enhanced ${if (account.ui.value.quota?.period == "subscription") "with your plan" else "today"} - $skipped skipped")
            }
        }
        val ok = mutableListOf<Photos.Imported>()
        val bad = mutableListOf<String>()
        for (u in todo) {
            try {
                ok += photos.import(u)
            } catch (e: ImportError) {
                bad += e.message ?: "The file can't be read."
            }
        }
        if (bad.isNotEmpty()) bus.toast(ToastKind.ERROR, if (bad.size == 1) bad[0] else "${bad.size} files skipped - ${bad[0]}")
        if (ok.isEmpty()) return
        val hadSelection = selected() != null
        val settings = _settings.value
        val added = ok.map { p ->
            QueueItem(id = UUID.randomUUID().toString(), file = p.file.path, name = p.name, size = p.size, width = p.width,
                height = p.height, settings = settings)
        }
        _items.update { it + added }
        if (!hadSelection || ok.size == 1) select(added.first().id)
        if (ok.size > 1) bus.toast(ToastKind.INFO, "${ok.size} photos added - press Enhance photo when ready")
        for (a in added) scope.launch { photos.thumbnail(File(a.file))?.let { bmp -> _thumbs.update { it + (a.id to bmp) } } }
    }

    // ------------------------------------------------------------------------------------------ running
    private fun settle(recordId: String?, status: String? = null, jobId: String? = null, outW: Int? = null, outH: Int? = null,
                       seconds: Double? = null, error: String? = null) =
        account.finish(recordId, status, jobId, outW, outH, seconds, error)

    private fun start(itemId: String) {
        val item = get(itemId) ?: return
        val keep = item.keepRecord
        if (keep != null) {                         // runs again: the quota record of its first run carries on
            patch(itemId) { it.copy(recordId = keep, keepRecord = null) }
            upload(itemId, keep)
            return
        }
        scope.launch {
            val res = account.reserve(item.name, item.size, item.settings.mode, item.settings.scale,
                item.width.takeIf { it > 0 }, item.height.takeIf { it > 0 })
            res.quota?.let { account.setQuota(it) }
            val cur = get(itemId)
            if (cur == null || cur.status != ItemStatus.UPLOADING) {          // removed / cancelled while reserving
                if (res.ok && res.id != null) settle(res.id, status = "cancelled")
                pump()
                return@launch
            }
            if (!res.ok) {
                // nothing more can start today: park this photo and everything still waiting
                _items.update { list ->
                    list.map { if (it.id == itemId || it.status == ItemStatus.WAITING) it.copy(status = ItemStatus.IDLE, stage = "idle", progress = 0.0) else it }
                }
                if (res.code == "offline" || res.code == "update_required") bus.toast(ToastKind.ERROR, res.message)
                else bus.showLimit(if (res.code == "blocked") "blocked" else "limit", res.message)
                return@launch
            }
            patch(itemId) { it.copy(recordId = res.id) }
            upload(itemId, res.id)
        }
    }

    /** Hands the photo to the engine. */
    private fun upload(itemId: String, recordId: String?) {
        scope.launch {
            val cur = get(itemId) ?: return@launch
            val r = engine.submit(cur.file, cur.name, cur.settings.toParams().toString())
            val err = r.objOrNull("error")
            val jobId = r.str("job_id")
            if (err != null || jobId == null) {
                val code = err?.str("code") ?: ""
                val msg = err?.str("message") ?: "Enhancing failed"
                if (code == "queue_full" || code == "engine_starting") {      // passes by itself: try again shortly
                    settle(recordId, status = "cancelled")
                    patch(itemId) { it.copy(status = ItemStatus.WAITING, stage = "waiting", recordId = null) }
                    cooldownUntil = SystemClock.elapsedRealtime() + 3000
                } else {
                    settle(recordId, status = "failed", error = msg)
                    patch(itemId) { it.copy(status = ItemStatus.FAILED, stage = "failed", error = msg) }
                    if (get(itemId) != null) bus.toast(ToastKind.ERROR, "${cur.name}: $msg")
                }
            } else if (get(itemId) == null) {                                  // removed while handing over
                engine.cancel(jobId)
                engine.delete(jobId)
                settle(recordId, status = "cancelled")
            } else {
                settle(recordId, jobId = jobId)
                patch(itemId) { it.copy(status = ItemStatus.QUEUED, stage = "queued", jobId = jobId) }
                poll()
            }
            pump()
        }
    }

    /** The enhancer could not finish it for a reason of its own: back in line, on the same quota record. */
    private fun runAgain(it: QueueItem, why: String?) {
        val reason = why ?: "the enhancer could not finish it"
        if (it.retried >= MAX_RETRIES) {
            settle(it.recordId, status = "failed", error = reason)
            patch(it.id) { x -> x.copy(status = ItemStatus.FAILED, stage = "failed", error = reason) }
            bus.toast(ToastKind.ERROR, "${it.name}: $reason")
            return
        }
        patch(it.id) { x ->
            x.copy(status = ItemStatus.WAITING, stage = "waiting", progress = 0.0, jobId = null, job = null, error = null,
                retried = x.retried + 1, keepRecord = x.recordId, recordId = null)
        }
    }

    /** The enhancer can't take photos (it did not start): the waiting photos fail with the reason. */
    private fun failWaiting(problem: String) {
        val failed = _items.value.filter { it.status == ItemStatus.WAITING }
        if (failed.isEmpty()) return
        for (it in failed) it.keepRecord?.let { rec -> settle(rec, status = "failed", error = problem) }
        _items.update { list -> list.map { if (it.status == ItemStatus.WAITING) it.copy(status = ItemStatus.FAILED, stage = "failed", error = problem, keepRecord = null) else it } }
        if (problem != toldProblem) {
            toldProblem = problem
            bus.toast(ToastKind.ERROR, problem)
        }
    }

    /** Starts photos while fewer than MAX_ACTIVE are with the engine. */
    fun pump() {
        val wait = cooldownUntil - SystemClock.elapsedRealtime()
        if (wait > 0) {
            if (pumpJob?.isActive != true) pumpJob = scope.launch { delay(wait + 50); pump() }
            return
        }
        val st = pack.state.value
        if (_items.value.any { it.status == ItemStatus.WAITING } && st is SetupState.Failed) failWaiting(st.message)
        while (st is SetupState.Ready) {
            val active = _items.value.count { it.status.isActive }
            val next = _items.value.firstOrNull { it.status == ItemStatus.WAITING }
            if (next == null || active >= MAX_ACTIVE) break
            patch(next.id) { it.copy(status = ItemStatus.UPLOADING, stage = "uploading", progress = 0.0, startedAt = System.currentTimeMillis(), recordId = null) }
            start(next.id)
        }
        // the whole batch finished? (photos never sent for enhancement don't count)
        val sent = _items.value.filter { it.status != ItemStatus.IDLE }
        if (sent.size > 1 && !batchAnnounced && sent.all { it.status.isFinished }) {
            batchAnnounced = true
            val ok = sent.count { it.status == ItemStatus.DONE }
            if (ok > 0) bus.toast(ToastKind.SUCCESS, "$ok of ${sent.size} photos enhanced")
        }
    }

    // ------------------------------------------------------------------------------------------ polling
    private fun poll() {
        if (polling) return
        polling = true
        scope.launch {
            while (true) {
                val tracked = _items.value.filter { it.jobId != null && (it.status == ItemStatus.QUEUED || it.status == ItemStatus.PROCESSING ||
                    (it.status == ItemStatus.DONE && it.job?.let { j -> j.has("png_ready") && !j.optBoolean("png_ready") } == true)) }
                if (tracked.isEmpty()) {
                    polling = false
                    return@launch
                }
                val res = try { engine.jobs(tracked.map { it.jobId!! }) } catch (e: Exception) { null }
                if (res == null || res.has("error")) {
                    failures++
                    if (failures >= 20) {              // ~12 s without an answer: stop instead of spinning forever
                        failures = 0
                        for (t in tracked) {
                            val cur = get(t.id)
                            if (cur != null && cur.status != ItemStatus.DONE && cur.jobId == t.jobId) runAgain(cur, "the enhancer stopped answering")
                        }
                        polling = false
                        pump()
                        return@launch
                    }
                } else {
                    failures = 0
                    onJobs(tracked, res)
                }
                delay(POLL_MS)
            }
        }
    }

    private fun onJobs(tracked: List<QueueItem>, res: JSONObject) {
        val byId = (res.arrOrNull("jobs")?.objects() ?: emptyList()).associateBy { it.str("job_id") }
        val missing = res.arrOrNull("missing")?.let { a -> (0 until a.length()).map { a.getString(it) } }?.toSet() ?: emptySet()
        var finished = false
        for (it in tracked) {
            val j = byId[it.jobId]
            val cur = get(it.id)
            if (j == null) {
                if (it.jobId in missing && cur != null && cur.jobId == it.jobId && cur.status != ItemStatus.DONE) {
                    runAgain(cur, "the enhancer stopped")
                    finished = true
                }
                continue
            }
            if (cur == null || cur.jobId != j.str("job_id")) continue          // removed / enhanced again meanwhile
            when (val status = j.str("status")) {
                "completed" -> {
                    if (cur.status != ItemStatus.DONE) {
                        finished = true
                        val result = j.objOrNull("result") ?: JSONObject()
                        val bench = result.objOrNull("benchmark") ?: JSONObject()
                        val inp = j.objOrNull("input") ?: JSONObject()
                        settle(cur.recordId, status = "completed", jobId = j.str("job_id"),
                            outW = result.intOrNull("width") ?: inp.intOrNull("output_width"),
                            outH = result.intOrNull("height") ?: inp.intOrNull("output_height"),
                            seconds = bench.doubleOrNull("total_seconds"))
                        if (batchAnnounced && result.length() > 0) {
                            bus.toast(ToastKind.SUCCESS, "Enhanced to ${result.optInt("width")}×${result.optInt("height")} in ${fmt1(bench.optDouble("total_seconds", 0.0))}s")
                        }
                    }
                    patch(it.id) { x -> x.copy(status = ItemStatus.DONE, stage = "done", progress = 100.0, job = j) }
                }
                "failed", "cancelled" -> {
                    val err = j.objOrNull("error")
                    val msg = err?.str("message")
                    if (err?.str("code") in RETRY_CODES) {
                        runAgain(cur, msg)
                        finished = true
                    } else {
                        settle(cur.recordId, status = status, error = msg)
                        patch(it.id) { x -> x.copy(status = if (status == "failed") ItemStatus.FAILED else ItemStatus.CANCELLED, stage = status, job = j, error = msg) }
                        if (status == "failed") bus.toast(ToastKind.ERROR, "${it.name}: ${msg ?: "processing failed"}")
                        finished = true
                    }
                }
                else -> {
                    val queued = status == "queued"
                    patch(it.id) { x ->
                        x.copy(status = if (queued) ItemStatus.QUEUED else ItemStatus.PROCESSING,
                            stage = if (queued) "queued" else (j.str("stage") ?: "processing"),
                            progress = j.optDouble("progress", 0.0), job = j, queuePosition = j.intOrNull("queue_position"))
                    }
                }
            }
        }
        if (finished) pump()
    }

    // ------------------------------------------------------------------------------------ editing the list
    private fun stop(it: QueueItem) {
        val id = it.jobId
        if (id != null) scope.launch { engine.cancel(id); engine.delete(id) }     // cancels if running, deletes results if finished
        if (it.status == ItemStatus.QUEUED || it.status == ItemStatus.PROCESSING) settle(it.recordId, status = "cancelled")
        if (it.keepRecord != null) settle(it.keepRecord, status = "cancelled")          // was waiting to run again
    }

    private fun dropFiles(it: QueueItem) {
        File(it.file).delete()
        _thumbs.update { m -> m - it.id }
        _analyses.update { m -> m.filterKeys { k -> !k.startsWith(it.id + ":") } }
    }

    fun remove(id: String) {
        val it = get(id) ?: return
        stop(it)
        _items.update { list -> list.filter { x -> x.id != id } }
        dropFiles(it)
        if (_selectedId.value == id) _selectedId.value = _items.value.firstOrNull()?.id
        pump()
    }

    fun clear() {
        for (it in _items.value) {
            stop(it)
            dropFiles(it)
        }
        _items.value = emptyList()
        _selectedId.value = null
    }

    /** Cancels a photo that is waiting or being enhanced (it stays in the list). */
    fun cancel(id: String) {
        val it = get(id) ?: return
        stop(it)
        patch(id) { x -> x.copy(status = ItemStatus.CANCELLED, stage = "cancelled", jobId = null, job = null, recordId = null, keepRecord = null) }
        pump()
    }

    /** Enhance idle photos, or enhance finished ones again, with these settings (all of them when ids is null). */
    fun enhance(settings: EnhanceSettings, ids: Set<String>? = null) {
        val targets = _items.value.filter { it.status.isStartable && (ids == null || it.id in ids) }
        if (targets.isEmpty()) return
        for (it in targets) it.jobId?.let { j -> scope.launch { engine.cancel(j); engine.delete(j) } }     // drop the old result
        if (targets.size > 1) batchAnnounced = false             // one summary toast instead of one per photo
        val tid = targets.map { it.id }.toSet()
        _items.update { list ->
            list.map {
                if (it.id in tid) it.copy(settings = settings, status = ItemStatus.WAITING, stage = "waiting", progress = 0.0, jobId = null,
                    job = null, error = null, recordId = null, retried = 0, keepRecord = null, startedAt = System.currentTimeMillis())
                else it
            }
        }
        pump()
    }

    /** The app is closing for good: running jobs are cancelled (their quota is refunded). */
    fun shutdown() {
        for (it in _items.value) if (it.status.isBusy) stop(it)
    }

    // --------------------------------------------------------------------------------------- derived
    fun stats(): Triple<Int, Int, Int> {
        val l = _items.value
        return Triple(l.size, l.count { it.status == ItemStatus.DONE }, l.count { it.status == ItemStatus.FAILED })
    }
}
