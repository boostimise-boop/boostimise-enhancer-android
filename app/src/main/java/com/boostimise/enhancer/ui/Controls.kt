package com.boostimise.enhancer.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.boostimise.enhancer.Analysis
import com.boostimise.enhancer.EnhanceSettings
import com.boostimise.enhancer.plural
import kotlin.math.roundToInt

/** Strength, face, denoise, sharpen and colour controls. Hidden: photos use each mode's own values.
 *  Set to true to show them again. */
const val SHOW_FINE_TUNING = false

val MODE_ITEMS = listOf(
    Triple("auto", "Auto", "sparkles"), Triple("face", "Face Enhance", "scan-face"),
    Triple("restore", "Photo Restore", "history"), Triple("upscale", "Upscale", "maximize-2"),
)
val MODE_HINT = mapOf(
    "auto" to "Analyze the photo and choose the pipeline automatically",
    "face" to "Prioritise AI face restoration",
    "restore" to "Old, blurry, noisy, scanned or heavily compressed photos",
    "upscale" to "Pure AI super-resolution",
)
private val FACE_MODELS = listOf(
    "auto" to "Auto (recommended)", "codeformer" to "Balanced", "gfpgan" to "Sharp restore", "compare" to "Compare both, keep most faithful",
)

/** A title that explains itself when tapped (the Windows app shows the same text as a tooltip). */
@Composable
fun HintTitle(title: String, hint: String, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    Column(modifier.clickable { open = !open }) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Txt(title, size = 14.sp, weight = FontWeight.SemiBold)
            Spacer(Modifier.width(4.dp))
            LIcon("info", C.MutedFg, 13.dp)
        }
        if (open) Txt(hint, size = 12.sp, color = C.MutedFg, lineHeight = 16.sp, modifier = Modifier.padding(top = 2.dp))
    }
}

/** A 0-100 % slider that can be on "Auto" (value null): the AUTO badge, or a reset button. */
@Composable
fun AutoSlider(title: String, hint: String, value: Double?, auto: Double?, enabled: Boolean, onChange: (Double?) -> Unit) {
    val shown = value ?: auto ?: 0.5
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            HintTitle(title, hint, Modifier.weight(1f))
            if (value == null) {
                BxBadge("Auto", BadgeKind.Secondary, upper = true)
            } else {
                IconBtn("rotate-ccw", { onChange(null) }, tint = C.MutedFg, size = 28.dp, iconSize = 13.dp, enabled = enabled)
            }
            Txt("${(shown * 100).roundToInt()}%", size = 12.sp, color = C.MutedFg, mono = true, modifier = Modifier.width(42.dp), align = androidx.compose.ui.text.style.TextAlign.End)
        }
        BxSlider((shown * 100).toFloat(), { onChange((it.roundToInt() / 100.0).coerceIn(0.0, 1.0)) }, Modifier.fillMaxWidth(), enabled = enabled, dim = value == null)
    }
}

@Composable
fun BxSelect(value: String, options: List<Pair<String, String>>, onChange: (String) -> Unit, enabled: Boolean = true, modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(10.dp)
    Box(modifier) {
        Row(
            Modifier.fillMaxWidth().height(44.dp).alpha(if (enabled) 1f else 0.5f).clip(shape).background(Color.White).border(1.dp, C.Border, shape)
                .clickable(enabled = enabled) { open = true }.padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Txt(options.firstOrNull { it.first == value }?.second ?: value, modifier = Modifier.weight(1f), maxLines = 1)
            LIcon("chevron-down", C.MutedFg, 16.dp)
        }
        DropdownMenu(open, { open = false }, modifier = Modifier.background(Color.White)) {
            for ((k, label) in options) {
                DropdownMenuItem(
                    text = { Txt(label, weight = if (k == value) FontWeight.SemiBold else FontWeight.Normal, color = if (k == value) C.Primary else C.Fg) },
                    onClick = { open = false; onChange(k) },
                    trailingIcon = if (k == value) ({ LIcon("check", C.Primary, 16.dp) }) else null,
                )
            }
        }
    }
}

@Composable
fun EnhancementControls(
    s: EnhanceSettings,
    analysis: Analysis?,
    inputSize: Pair<Int, Int>?,
    maxScale: Int,
    disabled: Boolean,
    busy: Boolean,
    applyAll: Boolean,
    photoCount: Int,
    enhanceCount: Int,
    onSettings: (EnhanceSettings) -> Unit,
    onApplyAll: (Boolean) -> Unit,
    onEnhance: () -> Unit,
) {
    var advanced by remember { mutableStateOf(false) }
    val on = !disabled
    Column(verticalArrangement = Arrangement.spacedBy(22.dp)) {
        // mode
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            SectionTitle("Enhancement")
            for (row in MODE_ITEMS.chunked(2)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    for ((v, text, icon) in row) {
                        BxTile(text, s.mode == v, { onSettings(s.withMode(v)) }, Modifier.weight(1f), icon = icon, enabled = on, height = 44.dp)
                    }
                }
            }
            Txt(MODE_HINT[s.mode].orEmpty(), size = 12.sp, color = C.MutedFg, lineHeight = 16.sp)
        }

        // scale
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionTitle("Upscale")
                Spacer(Modifier.weight(1f))
                if (inputSize != null) {
                    val (w, h) = inputSize
                    Txt("$w×$h → ${w * s.scale}×${h * s.scale}", size = 12.sp, color = C.MutedFg, mono = true, maxLines = 1)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (k in listOf(2, 4)) {
                    BxTile("$k×", s.scale == k, { onSettings(s.copy(scale = k)) }, Modifier.weight(1f), enabled = on && k <= maxScale, height = 42.dp, bold = true, center = true)
                }
            }
            if (maxScale < 4) Txt("4× is not available for this photo: the result would be too large.", size = 12.sp, color = C.MutedFg, lineHeight = 16.sp)
        }
        Separator()

        if (SHOW_FINE_TUNING) {
            // strength
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    HintTitle("Enhancement strength", "How much of the AI result is used. Lower keeps more of the original look.", Modifier.weight(1f))
                    Txt("${(s.strength * 100).roundToInt()}%", size = 12.sp, color = C.MutedFg, mono = true)
                }
                BxSlider((s.strength * 100).toFloat(), { onSettings(s.copy(strength = it.roundToInt() / 100.0)) }, Modifier.fillMaxWidth(), enabled = on)
            }

            // faces
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Txt("Face enhancement", size = 14.sp, weight = FontWeight.SemiBold)
                    if (analysis != null) BxBadge("${analysis.faces} ${plural(analysis.faces, "face")}", if (analysis.faces > 0) BadgeKind.Default else BadgeKind.Secondary)
                    Spacer(Modifier.weight(1f))
                    BxSwitch(s.faceEnhance, { onSettings(s.copy(faceEnhance = it)) }, enabled = on)
                }
                if (s.faceEnhance) {
                    Row(Modifier.clickable { advanced = !advanced }.padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        Txt("Face model & fidelity", size = 12.sp, color = C.MutedFg)
                        LIcon(if (advanced) "chevron-up" else "chevron-down", C.MutedFg, 14.dp)
                    }
                    if (advanced) {
                        Column(verticalArrangement = Arrangement.spacedBy(14.dp)) {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Txt("Model", size = 12.sp, color = C.MutedFg)
                                BxSelect(s.faceModel, FACE_MODELS, { onSettings(s.copy(faceModel = it)) }, enabled = on)
                            }
                            AutoSlider(
                                "Identity fidelity", "Higher preserves the person's identity and original features; lower restores more aggressively.",
                                s.fidelity, 0.7, on && s.faceModel != "gfpgan",
                            ) { onSettings(s.copy(fidelity = it)) }
                        }
                    }
                }
            }
            Separator()

            AutoSlider(
                "Denoise", "Removes camera, low-light and compression noise. Auto uses the measured noise level of your photo.",
                s.denoise, analysis?.recDenoise, on,
            ) { onSettings(s.copy(denoise = it)) }
            AutoSlider(
                "Sharpen", "Halo-free detail sharpening applied after upscaling. Restored faces are protected.",
                s.sharpen, analysis?.recSharpen, on,
            ) { onSettings(s.copy(sharpen = it)) }

            Row(verticalAlignment = Alignment.CenterVertically) {
                HintTitle("Color enhancement", "Gentle exposure, contrast, white-balance and vibrance correction with a built-in limit on colour change.", Modifier.weight(1f))
                BxSwitch(s.colorEnhance, { onSettings(s.copy(colorEnhance = it)) }, enabled = on)
            }
        }

        // apply to all
        val boxShape = RoundedCornerShape(10.dp)
        Row(
            Modifier.fillMaxWidth().clip(boxShape).background(tint(C.Muted, 0.4f)).border(1.dp, C.Border, boxShape)
                .clickable { onApplyAll(!applyAll) }.padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top,
        ) {
            BxCheck(applyAll, onApplyAll)
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Txt("Enhance all photos at once", size = 14.sp, weight = FontWeight.SemiBold)
                Txt(
                    if (applyAll) "One click enhances every photo${if (photoCount > 1) " ($photoCount)" else ""} with these settings."
                    else "Enhance photo runs on the selected photo only.",
                    size = 12.sp, color = C.MutedFg, lineHeight = 16.sp,
                )
            }
        }

        BxButton(
            if (busy) "Enhancing..." else if (applyAll && enhanceCount > 1) "ENHANCE $enhanceCount PHOTOS" else "ENHANCE PHOTO",
            onEnhance, full = true, variant = Btn.Brand, size = BtnSize.Xxl, icon = "wand-2", enabled = on && !busy, loading = false, weight = FontWeight.Bold,
        )
    }
}
