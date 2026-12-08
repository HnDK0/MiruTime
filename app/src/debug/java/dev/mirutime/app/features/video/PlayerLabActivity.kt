package dev.mirutime.app.features.video

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.mirutime.app.MiruApp
import kotlinx.coroutines.launch

/**
 * Debug-only Player Lab: paste a raw stream URL (`mega://`, HLS, progressive)
 * and hand it to the real player. `adb am start ... --es url <url>` auto-plays.
 *
 * Not shipped in release (debug source set + debug manifest).
 */
class PlayerLabActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val auto = intent?.getStringExtra(EXTRA_URL)?.takeIf { it.isNotBlank() }
        val autoClick = intent?.getStringExtra(EXTRA_CLICK).orEmpty()
        val autoClicks = intent?.getStringExtra(EXTRA_CLICKS)
            ?.split('|')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()
        val autoProbe = intent?.getStringExtra(EXTRA_PROBE)?.toBooleanStrictOrNull() ?: true
        val mode = intent?.getStringExtra(EXTRA_MODE)
        if (auto != null && mode == "play") {
            open(auto)
        }
        setContent {
            var url by remember { mutableStateOf(auto.orEmpty()) }
            var click by remember { mutableStateOf(autoClick) }
            var clicks by remember { mutableStateOf(autoClicks.joinToString("|")) }
            var capture by remember { mutableStateOf("") }
            val scope = rememberCoroutineScope()
            fun format(result: dev.mirutime.core.host.WebviewCaptureResult?): String =
                if (result == null) {
                    "capture: null (blocked / Cloudflare / timeout)"
                } else {
                    val media = result.media.take(4).joinToString("\n") { "${it.kind}: ${it.url}" }
                    val keys = result.localStorage.keys.take(4).joinToString(",")
                    "requests=${result.requests.size} media=${result.media.size}\n" +
                        "final=${result.finalUrl}\n" +
                        "localStorage=[$keys] probe=${result.probeJson != null}\n" +
                        media
                }

            fun clickPlan(): List<String> =
                clicks.split('|').map { it.trim() }.filter { it.isNotEmpty() }

            fun runCapture() {
                if (url.isBlank()) return
                capture = "capturing…"
                scope.launch {
                    capture = format(
                        (application as MiruApp).pluginGraph.captureDebug(
                            url.trim(),
                            click,
                            clickPlan(),
                        ),
                    )
                }
            }
            androidx.compose.runtime.LaunchedEffect(auto, autoClick, autoClicks, mode) {
                when (mode) {
                    "capture" -> {
                        capture = "capturing…"
                        capture = format(
                            (application as MiruApp).pluginGraph.captureDebug(
                                auto ?: return@LaunchedEffect,
                                autoClick,
                                autoClicks,
                                probe = autoProbe,
                            ),
                        )
                    }
                    "manual" -> {
                        capture = "visible capture…"
                        capture = format(
                            (application as MiruApp).pluginGraph.captureDebug(
                                auto ?: return@LaunchedEffect,
                                clickSelector = null,
                                clicks = emptyList(),
                                manual = true,
                            ),
                        )
                    }
                }
            }
            MaterialTheme {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("Player Lab (debug) — diagnostics", style = MaterialTheme.typography.titleMedium)
                    Text(
                        "Play hands the URL to the native player (no WebView). " +
                            "Inspect runs the hidden WebView capture to see what a page loads.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    TextField(
                        value = url,
                        onValueChange = { url = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Stream / page URL") },
                    )
                    TextField(
                        value = click,
                        onValueChange = { click = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Click selector (optional, e.g. #player-start)") },
                    )
                    TextField(
                        value = clicks,
                        onValueChange = { clicks = it },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("Multi-click selectors, '|'-separated (optional)") },
                    )
                    Button(
                        onClick = { if (url.isNotBlank()) open(url.trim()) },
                        enabled = url.isNotBlank(),
                    ) {
                        Text("Play (native)")
                    }
                    Button(
                        onClick = { runCapture() },
                        enabled = url.isNotBlank(),
                    ) {
                        Text("Inspect page load (hidden WebView)")
                    }
                    Button(
                        onClick = {
                            if (url.isBlank()) return@Button
                            capture = "visible capture…"
                            scope.launch {
                                capture = format(
                                    (application as MiruApp).pluginGraph.captureDebug(
                                        url.trim(),
                                        manual = true,
                                    ),
                                )
                            }
                        },
                        enabled = url.isNotBlank(),
                    ) {
                        Text("Manual capture (visible screen)")
                    }
                    Text(capture, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }

    private fun open(url: String) {
        startActivity(VideoPlayerActivity.intentDirect(this, url))
    }

    companion object {
        const val EXTRA_URL = "dev.mirutime.app.playerlab.URL"
        const val EXTRA_CLICK = "dev.mirutime.app.playerlab.CLICK"
        const val EXTRA_PROBE = "dev.mirutime.app.playerlab.PROBE"
        const val EXTRA_CLICKS = "dev.mirutime.app.playerlab.CLICKS"
        const val EXTRA_MODE = "dev.mirutime.app.playerlab.MODE"
    }
}
