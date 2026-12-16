package com.boostimise.enhancer.ui

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.boostimise.enhancer.Graph
import com.boostimise.enhancer.ToastKind
import com.boostimise.enhancer.core.Supabase
import com.boostimise.enhancer.core.jsonOf
import com.boostimise.enhancer.flagEmoji
import io.michaelrocks.libphonenumber.android.NumberParseException
import io.michaelrocks.libphonenumber.android.PhoneNumberUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class Country(val code: String, val name: String, val dial: String) {
    val flag: String = flagEmoji(code)
}

/** All countries with their calling codes (libphonenumber's data), and the number rules for each. */
object Countries {
    @Volatile private var util: PhoneNumberUtil? = null
    @Volatile private var list: List<Country>? = null

    fun util(ctx: Context): PhoneNumberUtil = util ?: synchronized(this) {
        util ?: PhoneNumberUtil.createInstance(ctx.applicationContext).also { util = it }
    }

    fun all(ctx: Context): List<Country> = list ?: synchronized(this) {
        list ?: run {
            val u = util(ctx)
            u.supportedRegions.map { r ->
                Country(r, Locale("", r).getDisplayCountry(Locale.ENGLISH).ifBlank { r }, "+${u.getCountryCodeForRegion(r)}")
            }.sortedBy { it.name.lowercase() }.also { list = it }
        }
    }

    fun pick(all: List<Country>, code: String?): String {
        val c = code?.uppercase()
        if (c != null && all.any { it.code == c }) return c
        val local = Locale.getDefault().country.uppercase()
        return if (all.any { it.code == local }) local else "US"
    }
}

/** Mobile number with a country-code picker, checked for the country and saved with save_my_profile. */
@Composable
fun PhoneForm(
    graph: Graph,
    defaultCountry: String?,
    defaultPhone: String?,
    defaultName: String?,
    askName: Boolean,
    submitLabel: String,
    onSaved: (String) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val countries by produceState<List<Country>?>(null) { value = withContext(Dispatchers.Default) { Countries.all(ctx) } }
    var country by remember { mutableStateOf<String?>(null) }
    var national by remember { mutableStateOf("") }
    var name by remember { mutableStateOf(defaultName.orEmpty()) }
    var error by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var picker by remember { mutableStateOf(false) }

    LaunchedEffect(countries) {
        val list = countries ?: return@LaunchedEffect
        if (country == null) {
            val u = Countries.util(ctx)
            val parsed = defaultPhone?.takeIf { it.isNotBlank() }?.let { runCatching { u.parse(it, null) }.getOrNull() }
            val c = parsed?.let { u.getRegionCodeForNumber(it) } ?: defaultCountry
            country = Countries.pick(list, c)
            if (parsed != null) national = u.getNationalSignificantNumber(parsed)
        }
    }

    val current = countries?.firstOrNull { it.code == country }
    val placeholder = remember(country) {
        val c = country
        if (c == null) "Mobile number" else try {
            val u = Countries.util(ctx)
            val ex = u.getExampleNumberForType(c, PhoneNumberUtil.PhoneNumberType.MOBILE)
            if (ex != null) u.format(ex, PhoneNumberUtil.PhoneNumberFormat.NATIONAL) else "Mobile number"
        } catch (_: Exception) {
            "Mobile number"
        }
    }

    fun submit() {
        error = null
        val c = country ?: return
        val u = Countries.util(ctx)
        val p = try { u.parse(national, c) } catch (_: NumberParseException) { null }
        if (p == null || !u.isValidNumber(p)) {
            error = "Enter a valid mobile number for the selected country."
            return
        }
        val e164 = u.format(p, PhoneNumberUtil.PhoneNumberFormat.E164)
        val params = jsonOf(
            "p_country" to (u.getRegionCodeForNumber(p) ?: c), "p_dial_code" to "+${p.countryCode}",
            "p_national" to u.getNationalSignificantNumber(p), "p_e164" to e164, "p_full_name" to if (askName) name else null,
        )
        busy = true
        scope.launch {
            try {
                val r = graph.account.rpc("save_my_profile", params)
                busy = false
                onSaved(r?.toString() ?: e164)
            } catch (e: Exception) {
                busy = false
                error = Supabase.dbMessage(e, "Could not save your number. Please try again.")
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
        if (askName) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Txt("Full name", weight = FontWeight.SemiBold)
                BxField(name, { if (it.length <= 120) name = it }, Modifier.fillMaxWidth(), placeholder = "Your name", enabled = !busy)
            }
        }
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Txt("Mobile number", weight = FontWeight.SemiBold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Top) {
                val shape = RoundedCornerShape(10.dp)
                Row(
                    Modifier.height(44.dp).clip(shape).background(Color.White).border(1.dp, C.Border, shape).clickable(enabled = !busy && countries != null) { picker = true }
                        .padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Txt(current?.flag ?: "🏳", size = 18.sp)
                    Txt(current?.dial ?: "+…", weight = FontWeight.Medium, mono = true)
                    LIcon("chevron-down", C.MutedFg, 14.dp)
                }
                BxField(
                    national, { v -> national = v.filter { ch -> ch.isDigit() || ch in " ()-" } }, Modifier.weight(1f),
                    placeholder = placeholder, invalid = error != null, enabled = !busy,
                    keyboard = KeyboardOptions(keyboardType = KeyboardType.Phone),
                )
            }
            if (error != null) {
                Txt(error!!, color = C.Destructive)
            } else {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    LIcon("smartphone", C.MutedFg, 14.dp)
                    Txt("We only use it for your account - never for spam.", size = 12.sp, color = C.MutedFg)
                }
            }
        }
        BxButton(submitLabel, { submit() }, full = true, loading = busy, enabled = countries != null && country != null)
    }

    if (picker) {
        CountryPicker(countries.orEmpty(), country, onDismiss = { picker = false }) { country = it; picker = false; error = null }
    }
}

@Composable
private fun CountryPicker(countries: List<Country>, selected: String?, onDismiss: () -> Unit, onPick: (String) -> Unit) {
    var q by remember { mutableStateOf("") }
    val shown = remember(q, countries) {
        val s = q.trim().lowercase().removePrefix("+")
        if (s.isEmpty()) countries
        else countries.filter { it.name.lowercase().contains(s) || it.code.lowercase() == s || it.dial.removePrefix("+").startsWith(s) }
    }
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val shape = RoundedCornerShape(18.dp)
        Column(
            Modifier.padding(16.dp).fillMaxWidth().heightIn(max = 560.dp).clip(shape).background(Color.White).border(1.dp, C.Border, shape).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BxField(q, { q = it }, Modifier.fillMaxWidth(), placeholder = "Search country or code...", leading = { LIcon("search", C.MutedFg, 16.dp) })
            if (shown.isEmpty()) {
                Txt("No country found.", color = C.MutedFg, modifier = Modifier.padding(vertical = 16.dp))
            } else {
                LazyColumn(Modifier.fillMaxWidth()) {
                    items(shown, key = { it.code }) { c ->
                        Row(
                            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(if (c.code == selected) tint(C.Primary, 0.08f) else Color.Transparent)
                                .clickable { onPick(c.code) }.padding(horizontal = 8.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Txt(c.flag, size = 18.sp)
                            Txt(c.name, modifier = Modifier.weight(1f), maxLines = 1)
                            Txt(c.dial, color = C.MutedFg, mono = true)
                        }
                    }
                }
            }
        }
    }
}

/** "Change mobile number" (Dashboard). */
@Composable
fun EditPhoneDialog(graph: Graph, phone: String?, country: String?, onDismiss: () -> Unit) {
    BxDialog(onDismiss, "Change mobile number", "Choose your country code and enter your mobile number.") {
        PhoneForm(graph, country, phone, null, askName = false, submitLabel = "Save") {
            graph.bus.toast(ToastKind.SUCCESS, "Mobile number updated")
            graph.account.refresh()
            onDismiss()
        }
    }
}
