package com.boostimise.enhancer.ui

import android.graphics.Bitmap
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.boostimise.enhancer.ToastKind
import com.boostimise.enhancer.ToastMsg
import kotlinx.coroutines.delay

// ------------------------------------------------------------------------------------------------- text
@Composable
fun Txt(
    text: String,
    modifier: Modifier = Modifier,
    size: TextUnit = 14.sp,
    weight: FontWeight = FontWeight.Normal,
    color: Color = C.Fg,
    mono: Boolean = false,
    align: TextAlign? = null,
    maxLines: Int = Int.MAX_VALUE,
    lineHeight: TextUnit = TextUnit.Unspecified,
    letterSpacing: TextUnit = TextUnit.Unspecified,
) {
    Text(
        text, modifier, color = color, fontSize = size, fontWeight = weight, textAlign = align, maxLines = maxLines,
        overflow = if (maxLines == Int.MAX_VALUE) TextOverflow.Clip else TextOverflow.Ellipsis,
        fontFamily = if (mono) FontFamily.Monospace else null, lineHeight = lineHeight, letterSpacing = letterSpacing,
    )
}

@Composable
fun SectionTitle(text: String) = Txt(text.uppercase(), size = 12.sp, weight = FontWeight.Bold, color = C.MutedFg, letterSpacing = 0.6.sp)

/** "Boost" in the text colour and "imise" in blue (the wordmark). */
@Composable
fun Wordmark(size: TextUnit = 20.sp, modifier: Modifier = Modifier) {
    Text(
        buildAnnotatedString {
            withStyle(SpanStyle(color = C.Navy)) { append("Boost") }
            withStyle(SpanStyle(color = C.Primary)) { append("imise") }
        },
        modifier, fontSize = size, fontWeight = FontWeight.ExtraBold,
    )
}

@Composable
fun Separator(modifier: Modifier = Modifier) {
    Box(modifier.fillMaxWidth().height(1.dp).background(C.Border))
}

// ----------------------------------------------------------------------------------------------- button
enum class Btn { Default, Brand, Outline, Secondary, Ghost, GhostMuted, Link, Destructive }

enum class BtnSize(val height: Dp, val font: TextUnit, val padH: Dp, val icon: Dp) {
    Xs(28.dp, 12.sp, 8.dp, 14.dp), Sm(34.dp, 13.sp, 12.dp, 14.dp), Md(42.dp, 14.sp, 16.dp, 16.dp),
    Lg(46.dp, 15.sp, 20.dp, 16.dp), Xl(50.dp, 16.sp, 20.dp, 18.dp), Xxl(56.dp, 16.sp, 24.dp, 20.dp),
}

@Composable
fun BxButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: String? = null,
    variant: Btn = Btn.Default,
    size: BtnSize = BtnSize.Md,
    enabled: Boolean = true,
    loading: Boolean = false,
    full: Boolean = false,
    weight: FontWeight = FontWeight.Medium,
    leading: (@Composable () -> Unit)? = null,
) {
    val shape = RoundedCornerShape(10.dp)
    val bg: Color
    val fg: Color
    var border: Color? = null
    when (variant) {
        Btn.Default -> { bg = C.Primary; fg = Color.White }
        Btn.Brand -> { bg = C.Primary; fg = Color.White }
        Btn.Outline -> { bg = Color.White; fg = C.Fg; border = C.Border }
        Btn.Secondary -> { bg = C.Muted; fg = C.Fg }
        Btn.Ghost -> { bg = Color.Transparent; fg = C.Fg }
        Btn.GhostMuted -> { bg = Color.Transparent; fg = C.MutedFg }
        Btn.Link -> { bg = Color.Transparent; fg = C.Primary }
        Btn.Destructive -> { bg = C.Destructive; fg = Color.White }
    }
    var m = modifier.then(if (full) Modifier.fillMaxWidth() else Modifier).height(size.height).alpha(if (enabled) 1f else 0.5f)
    if (variant == Btn.Brand) m = m.shadow(10.dp, shape, ambientColor = C.Primary.copy(alpha = 0.25f), spotColor = C.Primary.copy(alpha = 0.25f))
    m = m.clip(shape)
    m = if (variant == Btn.Brand) m.background(Brush.horizontalGradient(listOf(C.Primary, C.Sky))) else m.background(bg)
    if (border != null) m = m.border(1.dp, border, shape)
    Row(
        m.clickable(enabled = enabled && !loading, onClick = onClick).padding(horizontal = size.padH),
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
    ) {
        if (loading) Spinner(size.icon, fg) else if (leading != null) leading() else if (icon != null) LIcon(icon, fg, size.icon)
        if (text.isNotEmpty()) {
            if (loading || icon != null || leading != null) Spacer(Modifier.width(8.dp))
            Txt(text, size = size.font, weight = weight, color = fg, maxLines = 1)
        }
    }
}

/** A square icon-only button. */
@Composable
fun IconBtn(icon: String, onClick: () -> Unit, modifier: Modifier = Modifier, tint: Color = C.MutedFg, size: Dp = 36.dp, iconSize: Dp = 18.dp, enabled: Boolean = true) {
    Box(
        modifier.size(size).clip(CircleShape).alpha(if (enabled) 1f else 0.4f).clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) { LIcon(icon, tint, iconSize) }
}

// ---------------------------------------------------------------------------------------------- surfaces
@Composable
fun BxCard(
    modifier: Modifier = Modifier,
    padding: Dp = 16.dp,
    radius: Dp = 18.dp,
    bg: Color = C.Card,
    border: Color? = C.Border,
    shadow: Boolean = false,
    spacing: Dp = 12.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(radius)
    var m = modifier
    if (shadow) m = m.shadow(14.dp, shape, ambientColor = C.Navy.copy(alpha = 0.06f), spotColor = C.Navy.copy(alpha = 0.10f))
    m = m.clip(shape).background(bg)
    if (border != null) m = m.border(1.dp, border, shape)
    Column(m.padding(padding), verticalArrangement = Arrangement.spacedBy(spacing), content = content)
}

enum class BadgeKind { Default, Secondary, Outline, Destructive, Success, Amber }

@Composable
fun BxBadge(text: String, kind: BadgeKind = BadgeKind.Secondary, mono: Boolean = false, upper: Boolean = false, icon: String? = null, modifier: Modifier = Modifier) {
    val bg: Color
    val fg: Color
    var border: Color? = null
    when (kind) {
        BadgeKind.Default -> { bg = C.Primary; fg = Color.White }
        BadgeKind.Secondary -> { bg = C.Muted; fg = C.Fg }
        BadgeKind.Outline -> { bg = Color.Transparent; fg = C.Fg; border = C.Border }
        BadgeKind.Destructive -> { bg = tint(C.Destructive, 0.1f); fg = C.Destructive }
        BadgeKind.Success -> { bg = tint(C.Emerald, 0.12f); fg = C.Emerald700 }
        BadgeKind.Amber -> { bg = tint(C.Amber, 0.15f); fg = C.Amber600 }
    }
    val shape = RoundedCornerShape(50)
    var m = modifier.clip(shape).background(bg)
    if (border != null) m = m.border(1.dp, border, shape)
    Row(m.padding(horizontal = 10.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        if (icon != null) {
            LIcon(icon, fg, 12.dp)
            Spacer(Modifier.width(4.dp))
        }
        Txt(if (upper) text.uppercase() else text, size = 12.sp, weight = FontWeight.SemiBold, color = fg, mono = mono, maxLines = 1)
    }
}

@Composable
fun BxBar(fraction: Float, modifier: Modifier = Modifier, color: Color = C.Primary, height: Dp = 8.dp, minimum: Float = 0f, track: Color = C.Muted) {
    val f = fraction.coerceIn(0f, 1f).let { if (it > 0f) maxOf(it, minimum) else it }
    Box(modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(50)).background(track)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(f).clip(RoundedCornerShape(50)).background(color))
    }
}

@Composable
fun BxSwitch(checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) {
    val x by animateFloatAsState(if (checked) 1f else 0f, label = "switch")
    val track = if (checked) C.Primary else Color(0xFFCBD5E1)
    Box(
        Modifier.width(44.dp).height(26.dp).alpha(if (enabled) 1f else 0.5f).clip(RoundedCornerShape(50)).background(track)
            .clickable(enabled = enabled) { onChange(!checked) }.padding(3.dp),
    ) {
        Box(Modifier.padding(start = 18.dp * x).size(20.dp).clip(CircleShape).background(Color.White))
    }
}

@Composable
fun BxCheck(checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) {
    val shape = RoundedCornerShape(6.dp)
    Box(
        Modifier.size(22.dp).alpha(if (enabled) 1f else 0.5f).clip(shape).background(if (checked) C.Primary else Color.White)
            .border(1.dp, if (checked) C.Primary else Color(0xFFCBD5E1), shape).clickable(enabled = enabled) { onChange(!checked) },
        contentAlignment = Alignment.Center,
    ) { if (checked) LIcon("check", Color.White, 14.dp, strokeWidth = 3f) }
}

/** A 0..100 slider; ``dim`` greys the track (an automatic value). */
@Composable
fun BxSlider(value: Float, onChange: (Float) -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, dim: Boolean = false) {
    Slider(
        value = value, onValueChange = onChange, valueRange = 0f..100f, enabled = enabled, modifier = modifier.height(32.dp),
        colors = SliderDefaults.colors(
            thumbColor = if (dim) Color(0xFF94A3B8) else C.Primary,
            activeTrackColor = if (dim) Color(0xFF94A3B8) else C.Primary,
            inactiveTrackColor = C.Muted,
            disabledThumbColor = Color(0xFFCBD5E1), disabledActiveTrackColor = Color(0xFFCBD5E1), disabledInactiveTrackColor = C.Muted,
        ),
    )
}

/** The mode / scale tiles: a rounded box that is outlined in blue when picked. */
@Composable
fun BxTile(text: String, checked: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier, icon: String? = null, enabled: Boolean = true, height: Dp = 46.dp, bold: Boolean = false, center: Boolean = false) {
    val shape = RoundedCornerShape(10.dp)
    Row(
        modifier.height(height).alpha(if (enabled) 1f else 0.45f).clip(shape)
            .background(if (checked) tint(C.Primary, 0.08f) else Color.White)
            .border(if (checked) 1.5.dp else 1.dp, if (checked) C.Primary else C.Border, shape)
            .clickable(enabled = enabled, onClick = onClick).padding(horizontal = 12.dp),
        horizontalArrangement = if (center) Arrangement.Center else Arrangement.Start, verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            LIcon(icon, if (checked) C.Primary else C.MutedFg, 18.dp)
            Spacer(Modifier.width(8.dp))
        }
        Txt(text, size = if (bold) 16.sp else 14.sp, weight = if (checked || bold) FontWeight.Bold else FontWeight.Medium, color = if (checked) C.Primary else C.Fg, maxLines = 1)
    }
}

@Composable
fun BxField(
    value: String,
    onChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    invalid: Boolean = false,
    enabled: Boolean = true,
    keyboard: KeyboardOptions = KeyboardOptions.Default,
    singleLine: Boolean = true,
    minLines: Int = 1,
    leading: (@Composable () -> Unit)? = null,
) {
    val shape = RoundedCornerShape(10.dp)
    var focused by remember { mutableStateOf(false) }
    Row(
        modifier.heightIn(min = 44.dp).clip(shape).background(Color.White)
            .border(if (focused) 2.dp else 1.dp, if (invalid) C.Destructive else if (focused) C.Ring else C.Border, shape)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (leading != null) {
            leading()
            Spacer(Modifier.width(8.dp))
        }
        Box(Modifier.weight(1f)) {
            if (value.isEmpty()) Txt(placeholder, color = C.MutedFg.copy(alpha = 0.8f), maxLines = 1)
            BasicTextField(
                value = value, onValueChange = onChange, enabled = enabled, singleLine = singleLine, minLines = minLines,
                textStyle = TextStyle(color = C.Fg, fontSize = 15.sp), cursorBrush = SolidColor(C.Primary), keyboardOptions = keyboard,
                modifier = Modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused },
            )
        }
    }
}

// ---------------------------------------------------------------------------------------------- dialogs
@Composable
fun BxDialog(onDismiss: () -> Unit, title: String? = null, description: String? = null, dismissable: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismissRequest = { if (dismissable) onDismiss() }, properties = DialogProperties(dismissOnBackPress = dismissable, dismissOnClickOutside = dismissable, usePlatformDefaultWidth = false)) {
        val shape = RoundedCornerShape(18.dp)
        Column(
            Modifier.padding(horizontal = 20.dp).fillMaxWidth().widthIn(max = 448.dp).clip(shape).background(Color.White).border(1.dp, C.Border, shape).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (title != null) Txt(title, size = 18.sp, weight = FontWeight.Bold)
            if (description != null) Txt(description, color = C.MutedFg, size = 14.sp, lineHeight = 20.sp)
            content()
        }
    }
}

// --------------------------------------------------------------------------------------------- toasts
@Composable
fun ToastHost(toasts: kotlinx.coroutines.flow.SharedFlow<ToastMsg>, modifier: Modifier = Modifier) {
    var current by remember { mutableStateOf<ToastMsg?>(null) }
    LaunchedEffect(toasts) {
        toasts.collect { t ->
            current = t
            delay(if (t.kind == ToastKind.ERROR) 5200 else 3400)
            if (current?.id == t.id) current = null
        }
    }
    Box(modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.TopCenter) {
        AnimatedVisibility(current != null, enter = fadeIn() + slideInVertically { -it / 2 }, exit = fadeOut() + slideOutVertically { -it / 2 }) {
            val t = current ?: return@AnimatedVisibility
            val (icon, color) = when (t.kind) {
                ToastKind.SUCCESS -> "circle-check" to C.Emerald
                ToastKind.ERROR -> "circle-alert" to C.Destructive
                ToastKind.WARNING -> "triangle-alert" to C.Amber600
                ToastKind.INFO -> "info" to C.Primary
            }
            val shape = RoundedCornerShape(14.dp)
            Row(
                Modifier.fillMaxWidth().widthIn(max = 520.dp).shadow(16.dp, shape, ambientColor = C.Navy.copy(alpha = 0.12f), spotColor = C.Navy.copy(alpha = 0.18f))
                    .clip(shape).background(Color.White).border(1.dp, C.Border, shape).clickable { current = null }.padding(14.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top,
            ) {
                LIcon(icon, color, 18.dp, Modifier.padding(top = 1.dp))
                Txt(t.text, size = 14.sp, weight = FontWeight.Medium, modifier = Modifier.weight(1f))
            }
        }
    }
}

// ----------------------------------------------------------------------------------------------- misc
@Composable
fun Avatar(bitmap: Bitmap?, initials: String, size: Dp = 32.dp, modifier: Modifier = Modifier) {
    Box(modifier.size(size).clip(CircleShape).background(if (bitmap == null) tint(C.Primary, 0.12f) else Color.Transparent), contentAlignment = Alignment.Center) {
        if (bitmap != null) {
            androidx.compose.foundation.Image(bitmap.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
        } else {
            Txt(initials.take(2).uppercase(), size = (size.value * 0.4f).sp, weight = FontWeight.Bold, color = C.Primary)
        }
    }
}

/** The Google "G" (4 colours) for the sign-in button. */
@Composable
fun GoogleG(size: Dp = 20.dp) {
    val parts = remember {
        listOf(
            "M22.56 12.25c0-.78-.07-1.53-.2-2.25H12v4.26h5.92c-.26 1.37-1.04 2.53-2.21 3.31v2.77h3.57c2.08-1.92 3.28-4.74 3.28-8.09z" to Color(0xFF4285F4),
            "M12 23c2.97 0 5.46-.98 7.28-2.66l-3.57-2.77c-.98.66-2.23 1.06-3.71 1.06-2.86 0-5.29-1.93-6.16-4.53H2.18v2.84C3.99 20.53 7.7 23 12 23z" to Color(0xFF34A853),
            "M5.84 14.09c-.22-.66-.35-1.36-.35-2.09s.13-1.43.35-2.09V7.07H2.18C1.43 8.55 1 10.22 1 12s.43 3.45 1.18 4.93l2.85-2.22.81-.62z" to Color(0xFFFBBC05),
            "M12 5.38c1.62 0 3.06.56 4.21 1.64l3.15-3.15C17.45 2.09 14.97 1 12 1 7.7 1 3.99 3.47 2.18 7.07l3.66 2.84c.87-2.6 3.3-4.53 6.16-4.53z" to Color(0xFFEA4335),
        ).map { (d, c) -> PathParser().parsePathString(d).toPath() to c }
    }
    Canvas(Modifier.size(size)) {
        val k = this.size.minDimension / 24f
        scale(k, k, pivot = Offset.Zero) { for ((p, c) in parts) drawPath(p, c) }
    }
}

@Composable
fun Centered(content: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center, content = content)
}

@Composable
fun RowScope.Fill() = Spacer(Modifier.weight(1f))

val ScreenPadding = PaddingValues(horizontal = 16.dp)

@Composable
fun isWide(): Boolean = LocalConfiguration.current.screenWidthDp >= 700
