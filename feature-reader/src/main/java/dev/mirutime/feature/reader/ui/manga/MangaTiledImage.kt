package dev.mirutime.feature.reader.ui.manga

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.PointF
import android.net.Uri
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asAndroidColorFilter
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import com.davemorrissey.labs.subscaleview.ImageSource
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import com.davemorrissey.labs.subscaleview.decoder.CompatDecoderFactory
import com.davemorrissey.labs.subscaleview.decoder.SkiaImageRegionDecoder
import dev.mirutime.core.log.MiruLog
import java.io.File
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val TAG = "MangaTiled"

private const val MaxScale = 4f
private const val ZoomEpsilon = 0.01f
private const val SwipeWidthFraction = 0.18f
private const val SwipeSlope = 1.4f

/**
 * Zoom handle for one page. Pinch and pan belong to the tiled view; the pager
 * only needs to know whether the visible page is zoomed.
 */
internal class MangaZoomState {
    internal var view: SubsamplingScaleImageView? = null
    var zoomed by mutableStateOf(false)
        internal set

    fun reset() {
        val target = view ?: return
        if (target.isReady) target.setScaleAndCenter(target.minScale, target.center)
    }
}

/**
 * One manga page decoded from a local file with tile/region decoding.
 *
 * Gestures live inside the tiled view (NoveLA parity): SSIV consumes every
 * touch, so a Compose detector above it never sees taps. A [GestureDetector]
 * reports taps, the second tap of a double tap is suppressed so it can never
 * trigger SSIV's built-in double-tap zoom (zoom is pinch-only), and webtoon
 * pages return false from `onTouchEvent` so the vertical list keeps scrolling.
 */
/**
 * The placeholder is decoded at up to this many pixels (~1.2 MB as RGB_565). A fixed 1/8 was
 * blurry enough to read as "the page is not loaded yet"; 2x-4x is a few milliseconds and looks
 * like the page, so the swap to sharp tiles is no longer a visible pop.
 */
private const val PREVIEW_TARGET_PIXELS = 600_000L

@Composable
internal fun MangaTiledImage(
    file: File?,
    contentDescription: String,
    paged: Boolean,
    revision: Int = 0,
    zoomState: MangaZoomState? = null,
    onTap: ((Float) -> Unit)? = null,
    onDoubleTap: (() -> Unit)? = null,
    onSwipe: ((Int) -> Unit)? = null,
    onZoomChanged: (Boolean) -> Unit = {},
    onRatio: ((Float) -> Unit)? = null,
    onError: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    // ImageSource.uri() checks the file on disk while building the source, so
    // it must not run on the main thread.
    var imageSource by remember(file, revision) { mutableStateOf<ImageSource?>(null) }
    // The tiled decoder needs ~100 ms; until it draws, the page area was black ("the page
    // blinks"). A 1/8 bitmap decoded from the same file covers that gap with the page itself.
    var preview by remember { mutableStateOf<Bitmap?>(null) }
    var ready by remember { mutableStateOf(false) }
    LaunchedEffect(file, revision) {
        ready = false
        val current = file ?: return@LaunchedEffect
        val loaded = withContext(Dispatchers.IO) {
            val source = ImageSource.uri(Uri.fromFile(current))
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(current.absolutePath, bounds)
            var sample = 1
            while (bounds.outWidth > 0 && bounds.outHeight > 0 &&
                bounds.outWidth.toLong() * bounds.outHeight > PREVIEW_TARGET_PIXELS * sample * sample
            ) {
                sample *= 2
            }
            val options = BitmapFactory.Options().apply {
                inSampleSize = sample
                // The webtoon decodes its tiles as RGB_565; the placeholder does the same, which
                // halves the memory the comment above quotes.
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val bitmap = runCatching { BitmapFactory.decodeFile(current.absolutePath, options) }.getOrNull()
            source to bitmap
        }
        imageSource = loaded.first
        preview = loaded.second
    }
    Box(modifier.background(Color.Black)) {
        if (file == null) return@Box
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = { ctx ->
                MangaScaleImageView(ctx, interactive = paged).apply {
                    // A pooled decoder keeps up to four tiles per view. Cap each tile only on a
                    // device that really is short: 1024 px tiles visibly soften zoomed pages.
                    val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                    val memoryInfo = ActivityManager.MemoryInfo().also { am?.getMemoryInfo(it) }
                    // Physical RAM, not the heap class or free memory: a 4 GB AVD reports
                    // memoryClass 192 and free memory dips while the engine works, either of which
                    // would decode every page at half resolution.
                    val lowRam = dev.mirutime.feature.reader.MangaReaderLimits.isLowRam(memoryInfo.totalMem)
                    setRegionDecoderFactory(
                        CompatDecoderFactory(
                            SkiaImageRegionDecoder::class.java,
                            if (paged) Bitmap.Config.ARGB_8888 else Bitmap.Config.RGB_565,
                        ),
                    )
                    setMaxTileSize(if (lowRam) 1024 else 2048)
                    setMinimumTileDpi(if (lowRam) 120 else 180)
                    setPanLimit(SubsamplingScaleImageView.PAN_LIMIT_INSIDE)
                    setMinimumScaleType(SubsamplingScaleImageView.SCALE_TYPE_CENTER_INSIDE)
                    setMaxScale(MaxScale)
                    // Double-tap zoom is suppressed in onTouchEvent; quick
                    // scale would reintroduce it, so it stays off.
                    setQuickScaleEnabled(false)
                    onTapFraction = onTap
                    onDoubleTapAction = onDoubleTap
                    onSwipeDirection = onSwipe
                    setOnImageEventListener(object : SubsamplingScaleImageView.DefaultOnImageEventListener() {
                        override fun onReady() {
                            ready = true
                            preview = null
                            val ratio = if (sWidth > 0) sHeight.toFloat() / sWidth else 0f
                            if (ratio > 0f) onRatio?.invoke(ratio)
                            val pending = pendingScale
                            if (pending != null) {
                                pendingScale = null
                                setScaleAndCenter(
                                    pending.coerceIn(minScale, maxScale),
                                    pendingCenter ?: center,
                                )
                                pendingCenter = null
                            }
                        }

                        override fun onImageLoadError(e: Exception) {
                            onError()
                        }
                    })
                    setOnStateChangedListener(
                        object : SubsamplingScaleImageView.DefaultOnStateChangedListener() {
                            override fun onScaleChanged(newScale: Float, origin: Int) {
                                val zoomed = newScale > minScale + ZoomEpsilon
                                zoomState?.zoomed = zoomed
                                onZoomChanged(zoomed)
                            }

                            override fun onCenterChanged(newCenter: PointF, origin: Int) = Unit
                        },
                    )
                    this.contentDescription = contentDescription
                    zoomState?.view = this
                }
            },
            update = { view ->
                // The path is stable when a page is rewritten; the revision makes the view
                // drop its old decode and load the new bytes.
                val path = file.absolutePath + "#" + revision
                val source = imageSource
                if (source != null && view.tag != path) {
                    val oldScale = view.scale
                    val oldCenter = view.center
                    val zoomed = oldScale > view.minScale + ZoomEpsilon
                    MiruLog.event(
                        TAG, "tiled-image",
                        "revision" to revision, "paged" to paged, "zoomed" to zoomed,
                        "ratio" to if (view.sWidth > 0) view.sHeight.toFloat() / view.sWidth else 0f,
                    )
                    if (paged && zoomed) {
                        view.pendingScale = oldScale
                        view.pendingCenter = oldCenter
                    }
                    view.tag = path
                    view.recycle()
                    view.setImage(source)
                }
                view.contentDescription = contentDescription
                view.onTapFraction = onTap
                view.onDoubleTapAction = onDoubleTap
                view.onSwipeDirection = onSwipe
                if (paged) zoomState?.view = view
            },
            onRelease = { view ->
                if (zoomState?.view === view) {
                    zoomState?.view = null
                    zoomState?.zoomed = false
                }
                view.recycle()
            },
        )
        val placeholder = preview
        if (!ready && placeholder != null) {
            // Drawn above the still-empty tiled view; it takes no input, so gestures reach SSIV.
            Image(
                bitmap = placeholder.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

/**
 * NoveLA's touch model: SSIV 3.10 consumes every event and cannot disable its
 * own double-tap zoom, so the view reports taps itself and swallows the second
 * tap of a pair. Webtoon pages additionally return false so the list scrolls.
 */
private class MangaScaleImageView(
    context: Context,
    private val interactive: Boolean,
) : SubsamplingScaleImageView(context) {

    var onTapFraction: ((Float) -> Unit)? = null
    var onDoubleTapAction: (() -> Unit)? = null
    var onSwipeDirection: ((Int) -> Unit)? = null

    /** Zoom to restore after a translated page replaces the original (setImage resets it). */
    var pendingScale: Float? = null
    var pendingCenter: PointF? = null

    private var lastTapUpTime = 0L
    private var suppressGesture = false
    private var downX = 0f
    private var downY = 0f

    private val detector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                onTapFraction?.invoke(if (width > 0) e.x / width else 0.5f)
                return true
            }

            override fun onDoubleTap(e: MotionEvent): Boolean {
                onDoubleTapAction?.invoke()
                return true
            }
        },
    )

    override fun onTouchEvent(event: MotionEvent): Boolean {
        detector.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downX = event.x
                downY = event.y
                val isSecondTap = event.pointerCount == 1 &&
                    lastTapUpTime > 0L &&
                    event.eventTime - lastTapUpTime < ViewConfiguration.getDoubleTapTimeout()
                if (isSecondTap) {
                    lastTapUpTime = 0L
                    suppressGesture = true
                    return true
                }
            }

            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP -> {
                // A pinch is never a double tap: let SSIV keep its state.
                suppressGesture = false
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (suppressGesture) {
                    suppressGesture = false
                    lastTapUpTime = 0L
                    return true
                }
                if (event.pointerCount == 1) lastTapUpTime = event.eventTime
                val dx = event.x - downX
                val dy = event.y - downY
                val zoomed = isReady && scale > minScale + ZoomEpsilon
                if (!zoomed &&
                    abs(dx) > width * SwipeWidthFraction &&
                    abs(dx) > abs(dy) * SwipeSlope
                ) {
                    onSwipeDirection?.invoke(if (dx < 0f) 1 else -1)
                }
            }

            else -> if (suppressGesture) return true
        }
        if (!interactive) return false
        return super.onTouchEvent(event)
    }
}

/**
 * Applies a manga colour filter to whatever the page draws. saveLayer keeps it
 * working on every API level (RenderEffect needs 31+).
 */
internal fun Modifier.mangaColorFilter(filter: ColorFilter?): Modifier =
    if (filter == null) {
        this
    } else {
        drawWithCache {
            val paint = Paint().apply {
                colorFilter = filter.asAndroidColorFilter()
            }
            onDrawWithContent {
                val canvas = drawContext.canvas.nativeCanvas
                val checkpoint = canvas.saveLayer(null, paint)
                drawContent()
                canvas.restoreToCount(checkpoint)
            }
        }
    }
