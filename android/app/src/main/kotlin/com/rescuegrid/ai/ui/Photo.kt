package com.rescuegrid.ai.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.rescuegrid.ai.R
import com.rescuegrid.ai.data.b64
import com.rescuegrid.ai.data.unb64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.max

/**
 * A mesh envelope holds about 4 KB, so a photo travels as a small preview. Returns several sizes,
 * largest first; the sender uses the first that fits.
 */
fun previews(source: Bitmap): List<String> =
    listOf(200 to 45, 168 to 38, 136 to 32, 104 to 28, 80 to 24).map { (side, quality) ->
        val scale = (side.toFloat() / max(source.width, source.height)).coerceAtMost(1f)
        val small = Bitmap.createScaledBitmap(
            source, (source.width * scale).toInt().coerceAtLeast(1), (source.height * scale).toInt().coerceAtLeast(1), true,
        )
        @Suppress("DEPRECATION")
        val format = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP
        ByteArrayOutputStream().also { small.compress(format, quality, it) }.toByteArray().b64()
    }

/** Decodes a received preview. The bytes come from strangers, so oversized images are refused. */
fun decodePreview(encoded: String): ImageBitmap? = runCatching {
    if (encoded.isEmpty() || encoded.length > 8000) return null
    val bytes = encoded.unb64()
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    if (bounds.outWidth !in 1..640 || bounds.outHeight !in 1..640) return null
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
}.getOrNull()

@Composable
fun PhotoPreview(encoded: String, modifier: Modifier = Modifier) {
    val image = remember(encoded) { decodePreview(encoded) } ?: return
    Column(modifier) {
        Image(
            image, contentDescription = stringResource(R.string.photo),
            modifier = Modifier.widthIn(max = 240.dp).fillMaxWidth().heightIn(max = 200.dp)
                .clip(MaterialTheme.shapes.medium),
            contentScale = ContentScale.Fit,
        )
        Text(
            stringResource(R.string.photo_preview_note), style = MaterialTheme.typography.labelSmall,
            color = LocalStatus.current.muted,
        )
    }
}

class PhotoSource(val camera: () -> Unit, val gallery: () -> Unit)

/** Camera or gallery, neither of which needs a storage or camera permission. */
@Composable
fun rememberPhotoSource(onPhoto: (List<String>) -> Unit): PhotoSource {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val callback by rememberUpdatedState(onPhoto)

    val camera = rememberLauncherForActivityResult(ActivityResultContracts.TakePicturePreview()) { bitmap ->
        if (bitmap != null) callback(previews(bitmap))
    }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri: Uri? ->
        if (uri != null) scope.launch {
            val encoded = withContext(Dispatchers.IO) {
                runCatching {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                    var sample = 1
                    while (max(bounds.outWidth, bounds.outHeight) / sample > 800) sample *= 2
                    val options = BitmapFactory.Options().apply { inSampleSize = sample }
                    context.contentResolver.openInputStream(uri)
                        ?.use { BitmapFactory.decodeStream(it, null, options) }
                        ?.let(::previews)
                }.getOrNull()
            }
            if (encoded != null) callback(encoded)
        }
    }
    return remember(camera, gallery) {
        PhotoSource(
            camera = { runCatching { camera.launch(null) } },
            gallery = {
                runCatching { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
            },
        )
    }
}
