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
import android.os.SystemClock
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.coroutines.coroutineContext
import kotlin.math.max
import kotlin.math.roundToInt

private val ink = Color(0xFF111318)
private val panel = Color(0xFF1B1E25)
private val accent = Color(0xFFB7F36B)

private const val PLAYBACK_TICK_MS = 33L
private const val PREVIEW_MAX_DIMENSION = 1280
private const val FINE_RANGE_US = 20_000_000L

private class LoadedVideo(val durationUs: Long, val timeline: FrameTimeline, val previewWidth: Int, val previewHeight: Int, val firstFrame: Bitmap?)

class MainActivity : ComponentActivity() {
    private val prefs by lazy { getSharedPreferences("frame_extractor", MODE_PRIVATE) }
    private var videoUri by mutableStateOf<Uri?>(null)
    private var durationUs by mutableLongStateOf(0L)
    private var frameBitmap by mutableStateOf<Bitmap?>(null)
    private var selectedUs by mutableLongStateOf(0L)
    private var busy by mutableStateOf(false)
    private var isPlaying by mutableStateOf(false)

    private var timeline: FrameTimeline? = null
    private var decodeLoop: FrameDecodeLoop<Bitmap>? = null
    private var videoJob: Job? = null
    private var playJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val incoming = intent?.data ?: intent?.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        if (incoming != null) loadVideo(incoming)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(primary = accent, background = ink, surface = panel)) {
                ExtractorScreen(
                    uri = videoUri, durationUs = durationUs, selectedUs = selectedUs,
                    bitmap = frameBitmap, busy = busy, isPlaying = isPlaying,
                    fine = prefs.getBoolean("fine", true), byVideo = prefs.getBoolean("byVideo", false),
                    onPick = { picker.launch(arrayOf("video/*")) },
                    onScrub = { scrub(it) }, onScrubEnd = { showFrame(selectedUs, fullResolution = true) },
                    onStep = { step(it) }, onPlay = { togglePlayback() },
                    onSave = { saveFrame() }, onFine = { prefs.edit().putBoolean("fine", it).apply() },
                    onNaming = { prefs.edit().putBoolean("byVideo", it).apply() }
                )
            }
        }
    }

    private val picker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { try { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: Exception) {}; loadVideo(uri) }
    }

    override fun onStop() {
        pause()
        super.onStop()
    }

    /** Opens [uri] and serves its frame requests until another video replaces it. */
    private fun loadVideo(uri: Uri) {
        stopPlayback()
        videoJob?.cancel()
        videoUri = null; timeline = null; decodeLoop = null; durationUs = 0; selectedUs = 0; frameBitmap = null; busy = true
        videoJob = lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    withRetriever(uri) { retriever ->
                        val video = readVideo(uri, retriever)
                        val loop = FrameDecodeLoop(
                            decode = { decodeFrame(retriever, it, video) },
                            publish = { frame -> withContext(Dispatchers.Main) { frameBitmap = frame } },
                        )
                        withContext(Dispatchers.Main) {
                            videoUri = uri; timeline = video.timeline; decodeLoop = loop
                            durationUs = video.durationUs; selectedUs = video.timeline.startUs; frameBitmap = video.firstFrame
                            busy = false
                            prefs.edit().putString("recent", uri.toString()).apply()
                        }
                        loop.run()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                busy = false
                Toast.makeText(this@MainActivity, "Could not open this video", Toast.LENGTH_LONG).show()
            }
        }
    }

    private suspend fun readVideo(uri: Uri, retriever: MediaMetadataRetriever): LoadedVideo {
        fun metadata(key: Int) = retriever.extractMetadata(key)?.toLongOrNull() ?: 0L
        val duration = metadata(MediaMetadataRetriever.METADATA_KEY_DURATION) * 1000
        val timeline = FrameTimeline(readTimestamps(uri), duration)
        val width = metadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toInt()
        val height = metadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toInt()
        val sideways = metadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 != 0L
        val scale = PREVIEW_MAX_DIMENSION / max(width, height).coerceAtLeast(1).toFloat()
        // Zero means the video is small enough to preview at its own size.
        val previewWidth = if (scale < 1f) ((if (sideways) height else width) * scale).roundToInt().coerceAtLeast(1) else 0
        val previewHeight = if (scale < 1f) ((if (sideways) width else height) * scale).roundToInt().coerceAtLeast(1) else 0
        val firstFrame = retriever.getFrameAtTime(timeline.startUs, MediaMetadataRetriever.OPTION_CLOSEST)
        return LoadedVideo(duration, timeline, previewWidth, previewHeight, firstFrame)
    }

    private suspend fun readTimestamps(uri: Uri): LongArray {
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(this, uri, null)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(android.media.MediaFormat.KEY_MIME)?.startsWith("video/") == true
            } ?: return longArrayOf()
            extractor.selectTrack(track)
            val timestamps = ArrayList<Long>()
            while (extractor.sampleTrackIndex >= 0) {
                if (timestamps.size % 1024 == 0) coroutineContext.ensureActive()
                timestamps.add(extractor.sampleTime)
                extractor.advance()
            }
            return timestamps.toLongArray()
        } finally {
            extractor.release()
        }
    }

    private fun decodeFrame(retriever: MediaMetadataRetriever, request: FrameRequest, video: LoadedVideo): Bitmap? = try {
        if (!request.fullResolution && video.previewWidth > 0 && Build.VERSION.SDK_INT >= 27)
            retriever.getScaledFrameAtTime(request.positionUs, MediaMetadataRetriever.OPTION_CLOSEST, video.previewWidth, video.previewHeight)
        else retriever.getFrameAtTime(request.positionUs, MediaMetadataRetriever.OPTION_CLOSEST)
    } catch (_: Exception) { null }

    private inline fun <T> withRetriever(uri: Uri, block: (MediaMetadataRetriever) -> T): T {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(this, uri)
            return block(retriever)
        } finally {
            retriever.release()
        }
    }

    private fun showFrame(positionUs: Long, fullResolution: Boolean) {
        selectedUs = positionUs
        decodeLoop?.request(FrameRequest(positionUs, fullResolution))
    }

    private fun scrub(targetUs: Long) {
        val timeline = timeline ?: return
        stopPlayback()
        val position = timeline.snap(targetUs)
        if (position != selectedUs) showFrame(position, fullResolution = false)
    }

    private fun step(direction: Int) {
        val timeline = timeline ?: return
        stopPlayback()
        showFrame(timeline.step(selectedUs, direction), fullResolution = true)
    }

    private fun togglePlayback() {
        if (isPlaying) { pause(); return }
        val timeline = timeline ?: return
        val fromUs = if (timeline.isAtEnd(selectedUs)) timeline.startUs else selectedUs
        isPlaying = true
        playJob = lifecycleScope.launch {
            val startedMs = SystemClock.elapsedRealtime()
            while (true) {
                val tick = timeline.playbackAt(fromUs, (SystemClock.elapsedRealtime() - startedMs) * 1000)
                if (tick.positionUs != selectedUs) showFrame(tick.positionUs, fullResolution = false)
                if (tick.finished) break
                delay(PLAYBACK_TICK_MS)
            }
            pause()
        }
    }

    /** Stops playback and replaces the preview with the full-resolution frame. */
    private fun pause() {
        if (!isPlaying) return
        stopPlayback()
        showFrame(selectedUs, fullResolution = true)
    }

    private fun stopPlayback() {
        isPlaying = false
        playJob?.cancel()
    }

    private fun saveFrame() {
        if (Build.VERSION.SDK_INT < 29 && checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED) { requestPermissions(arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), 4); return }
        val uri = videoUri ?: return; val timeline = timeline ?: return
        pause()
        val at = selectedUs
        lifecycleScope.launch {
            val result = withContext(Dispatchers.IO) { try {
                val bmp = withRetriever(uri) { it.getFrameAtTime(at, MediaMetadataRetriever.OPTION_CLOSEST) } ?: error("No frame found")
                val videoName = contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else "video" } ?: "video"
                val safeBase = videoName.substringBeforeLast('.', videoName).replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "video" }
                val frameNumber = timeline.frameNumber(at)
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
private fun ExtractorScreen(uri: Uri?, durationUs: Long, selectedUs: Long, bitmap: Bitmap?, busy: Boolean, isPlaying: Boolean, fine: Boolean, byVideo: Boolean,
                            onPick: () -> Unit, onScrub: (Long) -> Unit, onScrubEnd: () -> Unit, onStep: (Int) -> Unit, onPlay: () -> Unit, onSave: () -> Unit, onFine: (Boolean) -> Unit, onNaming: (Boolean) -> Unit) {
    var settings by remember { mutableStateOf(false) }
    var fineEnabled by remember(fine) { mutableStateOf(fine) }
    // While the fine slider is held, its offset is measured from the position where the drag began.
    var fineAnchorUs by remember { mutableStateOf<Long?>(null) }
    var fineOffset by remember { mutableFloatStateOf(.5f) }
    var videoNames by remember(byVideo) { mutableStateOf(byVideo) }
    Column(Modifier.fillMaxSize().background(ink).safeDrawingPadding().padding(horizontal = 22.dp, vertical = 20.dp)) {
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
        Slider(value = if (durationUs == 0L) 0f else selectedUs.toFloat() / durationUs, onValueChange = { onScrub((durationUs.toDouble() * it).toLong()) }, onValueChangeFinished = onScrubEnd, enabled = durationUs > 0, colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent))
        if (fineEnabled) Slider(value = fineOffset, onValueChange = {
            val anchor = fineAnchorUs ?: selectedUs.also { start -> fineAnchorUs = start }
            fineOffset = it
            onScrub((anchor + ((it - .5f) * FINE_RANGE_US).toLong()).coerceIn(0, durationUs))
        }, onValueChangeFinished = { fineAnchorUs = null; fineOffset = .5f; onScrubEnd() }, enabled = durationUs > 0, colors = SliderDefaults.colors(thumbColor = accent, activeTrackColor = accent))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { onStep(-1) }, enabled = uri != null) { Icon(Icons.Default.SkipPrevious, "Previous frame", tint = Color.White) }
            IconButton(onClick = onPlay, enabled = uri != null, modifier = Modifier.size(54.dp)) { Icon(if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow, if (isPlaying) "Pause" else "Play", tint = accent, modifier = Modifier.size(34.dp)) }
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
