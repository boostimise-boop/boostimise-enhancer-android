package com.boostimise.enhancer

import com.boostimise.enhancer.core.arrOrNull
import com.boostimise.enhancer.core.boolOr
import com.boostimise.enhancer.core.doubleOrNull
import com.boostimise.enhancer.core.intOrNull
import com.boostimise.enhancer.core.objOrNull
import com.boostimise.enhancer.core.objects
import com.boostimise.enhancer.core.str
import org.json.JSONObject

// ------------------------------------------------------------------------------------------ account data
data class Quota(
    val kind: String, val limit: Int?, val used: Int, val remaining: Int?, val resetsAt: String,
    val period: String = "day",        // "subscription": the images of the whole subscription
    val renew: Boolean = false,        // a subscription is needed before anything can be enhanced
) {
    val leftLabel: String get() = if (period == "subscription") "left in your plan" else "left today"
}

fun JSONObject?.toQuota(): Quota? {
    val q = this ?: return null
    val kind = q.str("kind") ?: return null
    return Quota(kind, q.intOrNull("limit"), q.intOrNull("used") ?: 0, q.intOrNull("remaining"), q.str("resets_at") ?: "",
        q.str("period") ?: "day", q.boolOr("renew", false))
}

/** Daily limits: guest, user (null = unlimited) and the time zone the day resets in. */
data class Limits(val guest: Int, val user: Int?, val timezone: String)

fun JSONObject?.toLimits(): Limits? {
    val l = this ?: return null
    return Limits(l.intOrNull("guest") ?: 5, l.intOrNull("user"), l.str("timezone") ?: "UTC")
}

data class PlanInfo(val id: String?, val name: String?, val expiresAt: String?)

data class ProfileInfo(
    val fullName: String?, val avatarUrl: String?, val phone: String?, val phoneCountry: String?,
    val blocked: Boolean, val onboarded: Boolean,
)

data class AccountStatus(
    val quota: Quota?, val limits: Limits?, val plan: PlanInfo?, val profile: ProfileInfo?, val country: String?,
    val raw: JSONObject?,
)

fun JSONObject?.toStatus(): AccountStatus {
    val d = this ?: JSONObject()
    val p = d.objOrNull("profile")
    val plan = d.objOrNull("plan")
    return AccountStatus(
        quota = d.objOrNull("quota").toQuota(),
        limits = d.objOrNull("limits").toLimits(),
        plan = plan?.let { PlanInfo(it.str("id"), it.str("name"), it.str("expires_at")) },
        profile = p?.let {
            ProfileInfo(it.str("full_name"), it.str("avatar_url"), it.str("phone"), it.str("phone_country"),
                it.boolOr("blocked", false), it.boolOr("onboarded", false))
        },
        country = d.str("country"),
        raw = this,
    )
}

data class UserInfo(val id: String, val email: String?, val name: String?, val avatar: String?) {
    val firstName: String get() = (name ?: "").trim().split(" ").firstOrNull().orEmpty()
}

fun JSONObject?.toUser(): UserInfo? {
    val u = this ?: return null
    val id = u.str("id") ?: return null
    val meta = u.objOrNull("user_metadata")
    return UserInfo(id, u.str("email"), meta?.str("full_name") ?: meta?.str("name"), meta?.str("avatar_url") ?: meta?.str("picture"))
}

enum class AccountState { LOADING, SIGNED_OUT, ONBOARDING, BLOCKED, READY }

/** What the screens know about the account. */
data class AccountUi(
    val state: AccountState = AccountState.LOADING,
    val user: UserInfo? = null,
    val status: AccountStatus? = null,
    val publicLimits: Limits = Limits(5, null, "UTC"),
    val offline: Boolean = false,
    /** idle | waiting | working | error */
    val signIn: String = "idle",
    val signInMessage: String = "",
    val configured: Boolean = true,
    val tick: Long = 0,
) {
    val quota: Quota? get() = status?.quota
    val limits: Limits get() = status?.limits ?: publicLimits
    val profile: ProfileInfo? get() = status?.profile
    val plan: PlanInfo? get() = status?.plan

    /** The Google user with the profile's name and photo when it has them. */
    val displayUser: UserInfo?
        get() = user?.let { u -> u.copy(name = profile?.fullName?.takeIf { it.isNotBlank() } ?: u.name, avatar = profile?.avatarUrl ?: u.avatar) }
}

/** The answer of reserve_my_enhancement: ok (id may be null when it was not recorded) or a denial. */
data class Reservation(val ok: Boolean, val id: String?, val code: String = "", val message: String = "", val quota: Quota? = null)

// ----------------------------------------------------------------------------------------------- settings
const val MAX_UPLOAD_MB = 50.0

data class EnhanceSettings(
    val mode: String = "auto",
    val scale: Int = 2,
    val strength: Double = 0.8,
    val faceEnhance: Boolean = true,
    val faceModel: String = "auto",
    val fidelity: Double? = null,
    val denoise: Double? = null,
    val sharpen: Double? = null,
    val colorEnhance: Boolean = true,
    val quality: Int = 95,
) {
    /** The settings as the engine takes them (fidelity / denoise / sharpen are left out when automatic). */
    fun toParams(): JSONObject {
        val o = JSONObject()
            .put("mode", mode).put("scale", scale).put("strength", strength).put("face_enhance", faceEnhance)
            .put("face_model", faceModel).put("color_enhance", colorEnhance).put("quality", quality)
        fidelity?.let { o.put("fidelity", it) }
        denoise?.let { o.put("denoise", it) }
        sharpen?.let { o.put("sharpen", it) }
        return o
    }

    /** What each mode starts from (everything can still be changed). */
    fun withMode(m: String): EnhanceSettings = when (m) {
        "upscale" -> copy(mode = m, faceEnhance = false, colorEnhance = false, strength = 1.0, sharpen = null, denoise = null)
        "face" -> copy(mode = m, faceEnhance = true, colorEnhance = false, strength = 0.8)
        "restore" -> copy(mode = m, faceEnhance = true, colorEnhance = true, strength = 0.9)
        else -> copy(mode = m, faceEnhance = true, colorEnhance = true, strength = 0.8)
    }
}

val MODE_LABEL = mapOf("auto" to "Auto", "face" to "Face Enhance", "restore" to "Photo Restore", "upscale" to "Upscale")

// ------------------------------------------------------------------------------------------------ queue
enum class ItemStatus { IDLE, WAITING, UPLOADING, QUEUED, PROCESSING, DONE, FAILED, CANCELLED }

val ItemStatus.isActive: Boolean get() = this == ItemStatus.UPLOADING || this == ItemStatus.QUEUED || this == ItemStatus.PROCESSING
val ItemStatus.isBusy: Boolean get() = isActive || this == ItemStatus.WAITING
val ItemStatus.isFinished: Boolean get() = this == ItemStatus.DONE || this == ItemStatus.FAILED || this == ItemStatus.CANCELLED
val ItemStatus.isStartable: Boolean get() = this == ItemStatus.IDLE || isFinished

data class QueueItem(
    val id: String,
    val file: String,                 // path of our copy of the photo
    val name: String,
    val size: Long,
    val width: Int = 0,
    val height: Int = 0,
    val settings: EnhanceSettings = EnhanceSettings(),
    val status: ItemStatus = ItemStatus.IDLE,
    val stage: String = "idle",
    val progress: Double = 0.0,
    val jobId: String? = null,
    val job: JSONObject? = null,
    val error: String? = null,
    val startedAt: Long = System.currentTimeMillis(),
    val recordId: String? = null,     // quota record of the current run
    val keepRecord: String? = null,   // a quota record the next run goes on with
    val retried: Int = 0,
    val queuePosition: Int? = null,
    val tick: Int = 0,
)

/** The pieces of an analysis the screens show. */
class Analysis(val raw: JSONObject) {
    val a: JSONObject = raw.objOrNull("analysis") ?: JSONObject()
    val faces: Int = raw.arrOrNull("faces")?.length() ?: 0
    val recommended: JSONObject = raw.objOrNull("recommended") ?: JSONObject()
    val reasons: List<String> = (raw.objOrNull("plan")?.arrOrNull("reasons"))?.let { r -> (0 until r.length()).map { r.get(it).toString() } }.orEmpty()
    val maxScale: Int = raw.objOrNull("input")?.intOrNull("max_scale") ?: 4
    val quality: Int = (a.doubleOrNull("quality_score") ?: 0.0).roundToIntSafe()
    val width: Int = a.intOrNull("width") ?: 0
    val height: Int = a.intOrNull("height") ?: 0
    val megapixels: Double = a.doubleOrNull("megapixels") ?: 0.0
    val type: String = when (a.str("image_type")) { "illustration" -> "Illustration"; "document" -> "Document"; else -> "Photo" }
    val jpegQuality: Int? = a.intOrNull("jpeg_quality")
    val grayscale: Boolean = a.boolOr("grayscale", false)
    val sepia: Boolean = a.boolOr("sepia", false)
    val blur: Double = maxOf(0.0, ((a.doubleOrNull("blur") ?: 0.0) - 0.3) / 0.45)
    val noise: Double = a.doubleOrNull("noise") ?: 0.0
    val compression: Double = a.doubleOrNull("jpeg_artifacts") ?: 0.0
    val lowResolution: Double = a.doubleOrNull("low_resolution") ?: 0.0
    val recDenoise: Double? = recommended.doubleOrNull("denoise")
    val recSharpen: Double? = recommended.doubleOrNull("sharpen")
}

private fun Double.roundToIntSafe(): Int = if (isNaN()) 0 else Math.round(this).toInt()

/** What the result details show (from the finished job's result). */
class ResultInfo(val job: JSONObject) {
    val result: JSONObject = job.objOrNull("result") ?: JSONObject()
    val bench: JSONObject = result.objOrNull("benchmark") ?: JSONObject()
    val width: Int = result.intOrNull("width") ?: job.objOrNull("input")?.intOrNull("output_width") ?: 0
    val height: Int = result.intOrNull("height") ?: job.objOrNull("input")?.intOrNull("output_height") ?: 0
    val seconds: Double = bench.doubleOrNull("total_seconds") ?: 0.0
    val warnings: List<String> = result.objOrNull("validation")?.arrOrNull("warnings")?.let { w -> (0 until w.length()).map { w.get(it).toString() } }.orEmpty()
    val downscaled: Boolean = result.boolOr("preview_downscaled", false)
    val faceRestoration = result.arrOrNull("face_restoration")?.objects().orEmpty()
    val pngReady: Boolean = job.boolOr("png_ready", true)
}
