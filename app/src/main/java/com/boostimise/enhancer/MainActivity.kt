package com.boostimise.enhancer

import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.browser.customtabs.CustomTabsIntent
import com.boostimise.enhancer.ui.BoostimiseApp
import com.boostimise.enhancer.ui.BxTheme
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val graph: Graph get() = (application as App).graph

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT),
        )
        setContent { BxTheme { BoostimiseApp(graph, ::openLink) } }
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        graph.account.setForeground(true)
        graph.guard.check()
    }

    override fun onPause() {
        graph.account.setForeground(false)
        super.onPause()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        // in the background and nothing is being enhanced: let go of the models' memory
        if (level >= TRIM_MEMORY_UI_HIDDEN && graph.queue.activeCount() == 0) graph.pack.trimMemory()
    }

    /** Photos shared to the app from the gallery or another app. */
    private fun handleIntent(intent: Intent?) {
        intent ?: return
        val uris = mutableListOf<Uri>()
        when (intent.action) {
            Intent.ACTION_SEND -> uriExtra(intent)?.let { uris += it }
            Intent.ACTION_SEND_MULTIPLE -> uris += uriListExtra(intent)
            Intent.ACTION_VIEW -> intent.data?.takeIf { it.scheme == "content" || it.scheme == "file" }?.let { uris += it }
        }
        if (uris.isEmpty()) return
        graph.bus.tab.value = Tab.ENHANCER
        graph.scope.launch { graph.queue.addUris(uris) }
        intent.action = null
    }

    @Suppress("DEPRECATION")
    private fun uriExtra(intent: Intent): Uri? =
        if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else intent.getParcelableExtra(Intent.EXTRA_STREAM)

    @Suppress("DEPRECATION")
    private fun uriListExtra(intent: Intent): List<Uri> =
        (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
        else intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM)).orEmpty()

    /** Opens a web page in a browser tab on top of the app (sign-in, terms, privacy). */
    private fun openLink(url: String) {
        try {
            CustomTabsIntent.Builder().setShowTitle(true).build().launchUrl(this, Uri.parse(url))
        } catch (_: Exception) {
            try {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            } catch (_: Exception) {
            }
        }
    }
}
