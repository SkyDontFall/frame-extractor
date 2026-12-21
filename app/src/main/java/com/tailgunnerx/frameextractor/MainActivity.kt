package com.tailgunnerx.frameextractor

import android.Manifest
import android.content.ContentValues
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.MediaExtractor
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs

private val ink = Color(0xFF111318)
private val panel = Color(0xFF1B1E25)
private val accent = Color(0xFFB7F36B)

class MainActivity : ComponentActivity() {
    private val prefs by lazy { getSharedPreferences("frame_extractor", MODE_PRIVATE) }
    private var videoUri by mutableStateOf<Uri?>(null)
    private var durationUs by mutableLongStateOf(0L)
    private var timestamps by mutableStateOf<LongArray>(longArrayOf())
    private var frameBitmap by mutableStateOf<Bitmap?>(null)
    private var selectedUs by mutableLongStateOf(0L)
    private var busy by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val incoming = intent?.data ?: intent?.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        if (incoming != null) loadVideo(incoming)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = accent, background = ink, surface = panel)) {
                ExtractorScreen(
                    uri = videoUri, durationUs = durationUs, selectedUs = selectedUs,
                    bitmap = frameBitmap, busy = busy,
                    fine = prefs.getBoolean("fine", true), byVideo = prefs.getBoolean("byVideo", false),
                    onPick = { picker.launch(arrayOf("video/*")) },
                    onSelect = { seek(it) }, onStep = { step(it) }, onPlay = { play() },
                    onSave = { saveFrame() }, onFine = { prefs.edit().putBoolean("fine", it).apply() },
                    onNaming = { prefs.edit().putBoolean("byVideo", it).apply() }
                )
            }
        }
    }

    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}; loadVideo(uri) }
    }

    private fun loadVideo(uri: Uri) {
        videoUri = uri; selectedUs = 0; timestamps = longArrayOf(); frameBitmap = null; busy = true
        lifecycleScope.launch {
            try {
                val info = withContext(Dispatchers.IO) {
                    val r = MediaMetadataRetriever(); r.setDataSource(this@MainActivity, uri)
                    val d = (r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0L) * 1000
                    val b = r.getFrameAtTime(0, MediaMetadataRetriever.OPTION_CLOSEST)
                    val ex = MediaExtractor(); ex.setDataSource(this@MainActivity, uri, null)
                    val pts = ArrayList<Long>()
                    var videoTrack = -1
                    for (i in 0 until ex.trackCount) {
                        val mime = ex.getTrackFormat(i).getString(android.media.MediaFormat.KEY_MIME) ?: ""
                        if (mime.startsWith("video/")) { videoTrack = i; break }
                    }
                    if (videoTrack >= 0) {
                        ex.selectTrack(videoTrack)
                        var i = 0
                        while (i < 100_000 && ex.sampleTrackIndex >= 0) { pts.add(ex.sampleTime); ex.advance(); i++ }
                    }
                    ex.release(); r.release(); Triple(d, b, pts.sorted().toLongArray())
                }
                durationUs = info.first; frameBitmap = info.second; timestamps = info.third
                prefs.edit().putString("recent", uri.toString()).apply()
            } catch (_: Exception) { Toast.makeText(this@MainActivity, "Could not open this video", Toast.LENGTH_LONG).show() }
            busy = false
        }
    }

    private fun seek(target: Long) {
        selectedUs = target.coerceIn(0, durationUs)
        val closest = timestamps.minByOrNull { abs(it - selectedUs) }
        if (closest != null) selectedUs = closest.coerceIn(0, durationUs)
        val uri = videoUri ?: return
        lifecycleScope.launch {
            val bmp = withContext(Dispatchers.IO) { try { val r = MediaMetadataRetriever(); r.setDataSource(this@MainActivity, uri); val b = if (Build.VERSION.SDK_INT >= 27 && timestamps.isNotEmpty()) r.getFrameAtTime(selectedUs, MediaMetadataRetriever.OPTION_CLOSEST) else r.getFrameAtTime(selectedUs, MediaMetadataRetriever.OPTION_CLOSEST); r.release(); b } catch (_: Exception) { null } }
            if (bmp != null) frameBitmap = bmp
        }
    }
    private fun step(direction: Int) { val frame = if (timestamps.isNotEmpty()) timestamps.minByOrNull { abs(it - selectedUs) } ?: 33333L else 33333L; seek(selectedUs + direction * frame) }
    private fun play() { lifecycleScope.launch { repeat(300) { delay(100); if (selectedUs >= durationUs) return@launch; seek(selectedUs + 100000) } } }

    private fun saveFrame() {
        if (Build.VERSION.SDK_INT < 29 && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) { requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 4); return }
        val uri = videoUri ?: return; val at = selectedUs
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { try {
                val r = MediaMetadataRetriever(); r.setDataSource(this@MainActivity, uri); val bmp = r.getFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST) ?: error("No frame found"); r.release()
                val videoName = contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else "video" } ?: "video"
                val safeBase = videoName.substringBeforeLast('.', videoName).replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "video" }
                val frameNumber = timestamps.indexOfFirst { it >= at }.let { if (it >= 0) it + 1 else (at / 33333).toInt() + 1 }
                val name = if (prefs.getBoolean("byVideo", false)) "${safeBase}_frame${frameNumber}.png" else "ExtractedFrame_${at / 1000}ms.png"
                val values = ContentValues().apply { put(MediaStore.Images.Media.DISPLAY_NAME, name); put(MediaStore.Images.Media.MIME_TYPE, "image/png"); if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/FrameExtractor") }
                val out = contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("Could not create image")
                try { contentResolver.openOutputStream(out)?.use { if (!bmp.compress(Bitmap.CompressFormat.PNG, 100, it)) error("PNG encoding failed") } ?: error("Could not write image") } catch (e: Exception) { contentResolver.delete(out, null, null); throw e }
                bmp.recycle(); name
            } catch (_: Exception) { null } }
            Toast.makeText(this@MainActivity, if (result != null) "Saved $result" else "Could not save frame", Toast.LENGTH_LONG).show()
        }
    }
}

@Composable
private fun ExtractorScreen(uri: Uri?, durationUs: Long, selectedUs: Long, bitmap: Bitmap?, busy: Boolean, fine: Boolean, byVideo: Boolean,
                            onPick: () -> Unit, onSelect: (Long) -> Unit, onStep: (Int) -> Unit, onPlay: () -> Unit, onSave: () -> Unit, onFine: (Boolean) -> Unit, onNaming: (Boolean) -> Unit) {
    var settings by remember { mutableStateOf(false) }
    var fineEnabled by remember(fine) { mutableStateOf(fine) }
    var videoNames by remember(byVideo) { mutableStateOf(byVideo) }
    Column(Modifier.fillMaxSize().background(ink).padding(horizontal = 22.dp, vertical = 20.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Column { Text("FRAME EXTRACTOR", style = MaterialTheme.typography.labelMedium, color = accent, fontWeight = FontWeight.Bold); Text("Find the frame.", style = MaterialTheme.typography.headlineSmall, color = Color.White, fontWeight = FontWeight.Bold) }
            IconButton(onClick = { settings = true }) { Icon(Icons.Default.Settings, "Settings", tint = Color.White) }
        }
        Spacer(Modifier.height(22.dp))
        Box(Modifier.fillMaxWidth().weight(1f).background(panel, RoundedCornerShape(20.dp)), contentAlignment = Alignment.Center) {
            if (bitmap != null) Image(bitmap.asImageBitmap(), null, Modifier.fillMaxSize().padding(5.dp))
            else Column(horizontalAlignment = Alignment.CenterHorizontally) { Icon(Icons.Default.Movie, null, tint = accent, modifier = Modifier.size(48.dp)); Spacer(Modifier.height(12.dp)); Text(if (busy) "Opening video…" else "Choose a video to begin", color = Color.LightGray) }
        }
        Spacer(Modifier.height(16.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { Text(formatTime(selectedUs), color = Color.White, fontWeight = FontWeight.SemiBold); Text(formatTime(durationUs), color = Color.Gray) }
        Slider(value = if (durationUs == 0L) 0f else selectedUs.toFloat() / durationUs, onValueChange = { onSelect((durationUs * it).toLong()) }, enabled = durationUs > 0, colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent))
        if (fine) Slider(value = .5f, onValueChange = { onSelect((selectedUs + ((it - .5f) * 20_000_000).toLong()).coerceIn(0, durationUs)) }, enabled = durationUs > 0, colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { onStep(-1) }, enabled = uri != null) { Icon(Icons.Default.SkipPrevious, "Previous frame", tint = Color.White) }
            IconButton(onClick = onPlay, enabled = uri != null, modifier = Modifier.size(54.dp)) { Icon(Icons.Default.PlayArrow, "Play", tint = accent, modifier = Modifier.size(34.dp)) }
            IconButton(onClick = { onStep(1) }, enabled = uri != null) { Icon(Icons.Default.SkipNext, "Next frame", tint = Color.White) }
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = onPick, modifier = Modifier.weight(1f), shape = RoundedCornerShape(14.dp)) { Icon(Icons.Default.VideoLibrary, null); Spacer(Modifier.width(8.dp)); Text("Open video") }
            Button(onClick = onSave, enabled = uri != null, modifier = Modifier.weight(1f), shape = RoundedCornerShape(14.dp)) { Icon(Icons.Default.SaveAlt, null); Spacer(Modifier.width(8.dp)); Text("Save PNG") }
        }
    }
    if (settings) AlertDialog(onDismissRequest = { settings = false }, title = { Text("Settings") }, text = { Column {
        Row(verticalAlignment = Alignment.CenterVertically) { Text("Fine selection", Modifier.weight(1f)); Switch(fineEnabled, { fineEnabled = it; onFine(it) }) }
        Row(verticalAlignment = Alignment.CenterVertically) { Text("Name by video and frame", Modifier.weight(1f)); Switch(videoNames, { videoNames = it; onNaming(it) }) }
        TextButton(onClick = { settings = false }) { Text("Changelog · version 1.3") }
        TextButton(onClick = { settings = false }) { Text("GitHub repository") }
    } }, confirmButton = { TextButton(onClick = { settings = false }) { Text("Done") } })
}

private fun formatTime(us: Long): String { val total = us / 1_000_000; return String.format(Locale.US, "%02d:%02d.%03d", total / 60, total % 60, us / 1000 % 1000) }
