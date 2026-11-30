package com.emaginator.app.ui.editor

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.emaginator.app.ui.glass.Ic
import com.emaginator.app.ui.glass.LucideIcon
import com.emaginator.app.ui.glass.pressable
import com.emaginator.app.ui.theme.Palette

/** A place to get LUTs, and the input format its LUTs are made for. */
private data class LutSource(val name: String, val what: String, val input: String, val url: String)

/**
 * Places to download LUTs: the camera makers' own pages (free, official) and a large free community
 * library. Links open in the browser; nothing is fetched by the app itself. Download the .cube or .zip,
 * then tap Import.
 */
private val sources = listOf(
    LutSource("FreshLUTs", "Thousands of free creative LUTs, with before / after previews", "Mostly Rec.709", "https://freshluts.com"),
    LutSource("ARRI LUT Generator", "Official ARRI LogC3 conversions and looks", "LogC3", "https://www.arri.com/en/learn-help/learn-help-camera-system/tools/lut-generator"),
    LutSource("ARRI Look Library", "Official ARRI creative looks (LogC3 and LogC4 sets)", "LogC3 / LogC4", "https://www.arri.com/look-library"),
    LutSource("RED Creative LUT Kit", "Official RED creative looks", "Log3G10", "https://eu.red.com/download/red-creative-lut-kit"),
    LutSource("Sony LUT library", "Official Sony looks and S-Log3 conversions", "S-Log3", "https://pro.sony/en_IN/technology/professional-video-lut-look-up-table"),
    LutSource("Search the web", "Free .cube LUT packs from anywhere", "Check each pack", "https://www.google.com/search?q=free+.cube+LUT+pack+download"),
)

@Composable
internal fun LutSourcesDialog(onDismiss: () -> Unit, onImport: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Palette.Graphite,
        title = { Text("Find LUTs online", color = Palette.Text) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    "Download a .cube file or a .zip pack in your browser, then tap Import. " +
                        "Set each LUT's input to the format shown here so it looks right.",
                    style = MaterialTheme.typography.bodySmall, color = Palette.TextDim,
                )
                Spacer(Modifier.height(12.dp))
                sources.forEach { s ->
                    Row(
                        Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(14.dp))
                            .background(Color.White.copy(alpha = 0.06f))
                            .pressable({
                                runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(s.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                                    .onFailure { Toast.makeText(context, "No browser found", Toast.LENGTH_SHORT).show() }
                            })
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(s.name, style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold), color = Palette.Text)
                            Text(s.what, style = MaterialTheme.typography.labelSmall, color = Palette.TextDim)
                            Text("Input: ${s.input}", style = MaterialTheme.typography.labelSmall, color = Palette.Accent)
                        }
                        Spacer(Modifier.width(8.dp))
                        LucideIcon(Ic.Share, "Open in browser", size = 16.dp, tint = Palette.TextDim)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onDismiss(); onImport() }) { Text("Import a file", color = Palette.Accent) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Close", color = Palette.TextDim) } },
    )
}
