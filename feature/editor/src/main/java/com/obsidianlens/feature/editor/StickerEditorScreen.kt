package com.obsidianlens.feature.editor

import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas as AndroidCanvas
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path as AndroidPath
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.roundToInt

private const val MAX_PHOTO_SIDE = 2048

internal fun decodeLocalPhoto(context: Context, uri: Uri, maxSide: Int = MAX_PHOTO_SIDE): Bitmap {
    require(uri.scheme == "content") { "Only a local photo can be used." }
    if (Build.VERSION.SDK_INT >= 28) {
        return ImageDecoder.decodeBitmap(ImageDecoder.createSource(context.contentResolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val w = info.size.width
            val h = info.size.height
            val scale = minOf(1f, maxSide.toFloat() / max(w, h))
            decoder.setTargetSize((w * scale).roundToInt().coerceAtLeast(1), (h * scale).roundToInt().coerceAtLeast(1))
        }
    }
    val resolver = context.contentResolver
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    require(bounds.outWidth > 0 && bounds.outHeight > 0) { "This photo format could not be opened." }
    var sample = 1
    while (max(bounds.outWidth, bounds.outHeight) / sample > maxSide) sample *= 2
    val bitmap = resolver.openInputStream(uri)?.use {
        BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        })
    } ?: throw IOException("This photo could not be opened.")
    val orientation = resolver.openInputStream(uri)?.use {
        runCatching { ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL) }
            .getOrDefault(ExifInterface.ORIENTATION_NORMAL)
    } ?: ExifInterface.ORIENTATION_NORMAL
    val matrix = Matrix()
    when (orientation) {
        ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
        ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
        ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
        ExifInterface.ORIENTATION_TRANSPOSE -> { matrix.setRotate(90f); matrix.postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
        ExifInterface.ORIENTATION_TRANSVERSE -> { matrix.setRotate(-90f); matrix.postScale(-1f, 1f) }
        ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(-90f)
    }
    if (matrix.isIdentity) return bitmap
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true).also {
        if (it !== bitmap) bitmap.recycle()
    }
}

private fun renderSticker(source: Bitmap, outline: List<StickerPoint>?): Bitmap {
    val bounds = StickerGeometry.selectionBounds(outline) ?: throw IllegalArgumentException("Draw a larger closed outline.")
    val fitted = StickerGeometry.fit(source.width, source.height, bounds)
    val scaleX = fitted.width / bounds.width
    val scaleY = fitted.height / bounds.height
    fun x(p: Float) = fitted.left + (p - bounds.left) * scaleX
    fun y(p: Float) = fitted.top + (p - bounds.top) * scaleY
    val side = StickerGeometry.OUTPUT_SIZE
    val output = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(output)
    val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    canvas.drawBitmap(source, null, RectF(x(0f), y(0f), x(1f), y(1f)), paint)
    if (outline != null) {
        val mask = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        try {
            val path = AndroidPath().apply {
                moveTo(x(outline.first().x), y(outline.first().y))
                outline.drop(1).forEach { lineTo(x(it.x), y(it.y)) }
                close()
            }
            AndroidCanvas(mask).drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = android.graphics.Color.WHITE })
            paint.xfermode = PorterDuffXfermode(PorterDuff.Mode.DST_IN)
            canvas.drawBitmap(mask, 0f, 0f, paint)
        } finally {
            mask.recycle()
        }
    }
    return output
}

private fun stickerName() = "Sticker_${UUID.randomUUID().toString().take(8)}.png"

private fun writePng(bitmap: Bitmap, stream: java.io.OutputStream) {
    if (!bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream)) throw IOException("PNG encoding failed.")
}

private fun saveSticker(context: Context, bitmap: Bitmap): Uri {
    check(Build.VERSION.SDK_INT >= 29)
    val resolver = context.contentResolver
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, stickerName())
        put(MediaStore.Images.Media.MIME_TYPE, "image/png")
        put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/Obsidian Stickers")
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
        ?: throw IOException("Unable to create sticker.")
    try {
        resolver.openOutputStream(uri)?.use { writePng(bitmap, it) } ?: throw IOException("Unable to write sticker.")
        val publish = ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }
        check(resolver.update(uri, publish, null, null) > 0) { "Unable to publish sticker." }
        return uri
    } catch (e: Exception) {
        runCatching { resolver.delete(uri, null, null) }
        throw e
    }
}

private fun stageStickerShare(context: Context, bitmap: Bitmap): Uri {
    // The existing provider grants read-only access to individual temporary share files.
    val dir = File(context.cacheDir, "sanitized_shares").apply { mkdirs() }
    val file = File(dir, stickerName())
    try {
        file.outputStream().use { writePng(bitmap, it) }
        return FileProvider.getUriForFile(context, "${context.packageName}.obsidian.shareprovider", file)
    } catch (e: Exception) {
        file.delete()
        throw e
    }
}

@Composable
fun StickerEditorScreen(sourceUri: Uri, onBack: () -> Unit, onSaved: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var source by remember(sourceUri) { mutableStateOf<Bitmap?>(null) }
    var outline by remember(sourceUri) { mutableStateOf<List<StickerPoint>>(emptyList()) }
    var preview by remember(sourceUri) { mutableStateOf<Bitmap?>(null) }
    var loading by remember(sourceUri) { mutableStateOf(true) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(sourceUri) {
        try {
            source = withContext(Dispatchers.IO) { decodeLocalPhoto(context, sourceUri) }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { message = "Unable to open this local photo. Try a PNG or JPEG." }
        finally { loading = false }
    }

    fun runExport(action: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = null
        scope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { message = "Couldn't complete the sticker operation. Please try again." }
            finally { busy = false }
        }
    }
    val documentPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/png")) { uri ->
        val output = preview
        if (uri != null && output != null) runExport {
            withContext(Dispatchers.IO) {
                context.contentResolver.openOutputStream(uri)?.use { writePng(output, it) }
                    ?: throw IOException("Unable to write sticker.")
            }
            message = "Sticker saved."
            onSaved()
        }
    }
    fun makePreview(points: List<StickerPoint>?) {
        val bitmap = source ?: return
        runExport { preview = withContext(Dispatchers.Default) { renderSticker(bitmap, points) } }
    }

    Column(
        Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)
            .statusBarsPadding().navigationBarsPadding().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack, enabled = !busy) {
                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "Back")
            }
            Text("Sticker maker", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
            Text("OFFLINE", color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.labelSmall)
        }
        Text(
            if (preview == null) "Trace around your subject, or use the entire image."
            else "Transparent PNG · 512 × 512",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        BoxWithConstraints(
            Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center,
        ) {
            val shown = preview ?: source
            if (loading || busy) {
                CircularProgressIndicator()
            } else if (shown != null) {
                val ratio = shown.width.toFloat() / shown.height
                val width = minOf(maxWidth, maxHeight * ratio)
                val boxHeight = width / ratio
                val isPreview = preview != null
                Box(Modifier.width(width).height(boxHeight)) {
                    Canvas(Modifier.matchParentSize()) {
                        val cell = 12.dp.toPx()
                        for (row in 0 until ceil(size.height / cell).toInt()) {
                            for (col in 0 until ceil(size.width / cell).toInt()) {
                                drawRect(
                                    if ((row + col) % 2 == 0) Color(0xff343640) else Color(0xff22242b),
                                    topLeft = Offset(col * cell, row * cell),
                                    size = Size(minOf(cell, size.width - col * cell), minOf(cell, size.height - row * cell)),
                                )
                            }
                        }
                    }
                    Image(remember(shown) { shown.asImageBitmap() }, "Sticker image", Modifier.matchParentSize(), contentScale = ContentScale.FillBounds)
                    if (!isPreview) {
                        val pathColor = MaterialTheme.colorScheme.primary
                        Canvas(Modifier.matchParentSize().testTag("sticker_outline").pointerInput(shown) {
                            fun point(p: Offset) = StickerPoint((p.x / size.width).coerceIn(0f, 1f),
                                (p.y / size.height).coerceIn(0f, 1f))
                            detectDragGestures(
                                onDragStart = { outline = listOf(point(it)); message = null },
                                onDragCancel = { outline = emptyList() },
                                onDrag = { change, _ ->
                                    change.consume()
                                    if (outline.size < 4096) outline = outline + point(change.position)
                                },
                            )
                        }) {
                            if (outline.size > 1) {
                                val path = Path().apply {
                                    moveTo(outline.first().x * size.width, outline.first().y * size.height)
                                    outline.drop(1).forEach { lineTo(it.x * size.width, it.y * size.height) }
                                    close()
                                }
                                drawPath(path, pathColor.copy(alpha = 0.18f))
                                drawPath(path, pathColor, style = Stroke(width = 2.dp.toPx()))
                            }
                        }
                    }
                }
            } else Text("No photo available.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        message?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurface) }
        if (preview == null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { outline = emptyList(); message = null }, enabled = outline.isNotEmpty() && !busy,
                    modifier = Modifier.weight(1f)) { Text("Reset outline") }
                OutlinedButton(onClick = { makePreview(null) }, enabled = source != null && !busy,
                    modifier = Modifier.weight(1f)) { Text("Whole image") }
            }
            Button(onClick = { makePreview(outline.toList()) },
                enabled = !busy && source != null && StickerGeometry.selectionBounds(outline) != null,
                modifier = Modifier.fillMaxWidth().testTag("sticker_preview")) { Text("Preview cut-out") }
        } else {
            OutlinedButton(onClick = { preview = null; message = null }, enabled = !busy, modifier = Modifier.fillMaxWidth()) {
                Text("Adjust outline")
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    val output = preview ?: return@OutlinedButton
                    if (Build.VERSION.SDK_INT < 29) {
                        documentPicker.launch(stickerName())
                    } else runExport {
                        withContext(Dispatchers.IO) { saveSticker(context, output) }
                        message = "Saved to Pictures/Obsidian Stickers."
                        onSaved()
                    }
                }, enabled = !busy, modifier = Modifier.weight(1f).testTag("sticker_save")) { Text("Save") }
                Button(onClick = {
                    val output = preview ?: return@Button
                    runExport {
                        val uri = withContext(Dispatchers.IO) { stageStickerShare(context, output) }
                        val intent = Intent(Intent.ACTION_SEND).apply {
                            type = "image/png"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            clipData = ClipData.newRawUri("Sticker", uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(intent, "Share sticker"))
                    }
                }, enabled = !busy, modifier = Modifier.weight(1f).testTag("sticker_share")) { Text("Share") }
            }
        }
    }
}
