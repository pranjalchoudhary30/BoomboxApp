package iad1tya.echo.music.ui.component

import android.graphics.Movie
import android.os.SystemClock
import android.view.View
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.viewinterop.AndroidView
import android.content.Context
import android.graphics.Canvas
import kotlinx.coroutines.delay

/**
 * Full-screen splash animation overlay using Android's built-in Movie class.
 * Plays the raw GIF from res/raw/splash_animation.gif.
 * Fades out after [durationMs] milliseconds.
 */
@Composable
fun GifSplashOverlay(
    modifier: Modifier = Modifier,
    durationMs: Long = 2600L,
    onFinished: () -> Unit = {}
) {
    var visible by remember { mutableStateOf(true) }
    var animationDone by remember { mutableStateOf(false) }

    // Start the exit timer
    LaunchedEffect(Unit) {
        delay(durationMs)
        animationDone = true
        delay(500) // let fade complete
        visible = false
        onFinished()
    }

    val alpha by animateFloatAsState(
        targetValue = if (animationDone) 0f else 1f,
        animationSpec = tween(durationMillis = 500),
        label = "splash_fade"
    )

    if (visible) {
        Box(
            modifier = modifier
                .fillMaxSize()
                .graphicsLayer { this.alpha = alpha }
                .background(Color.Black),
            contentAlignment = Alignment.Center
        ) {
            AndroidView(
                factory = { context ->
                    GifMovieView(context)
                },
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

/**
 * Custom View that decodes and renders an animated GIF using android.graphics.Movie.
 */
class GifMovieView(context: Context) : View(context) {
    private var movie: Movie? = null
    private var movieStart: Long = 0L
    private val contentScale = 0.9f

    init {
        setLayerType(LAYER_TYPE_SOFTWARE, null) // Required for Movie to render
        try {
            val stream = context.resources.openRawResource(
                context.resources.getIdentifier("splash_animation", "raw", context.packageName)
            )
            movie = Movie.decodeStream(stream)
            stream.close()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val m = movie ?: return
        val now = SystemClock.uptimeMillis()
        if (movieStart == 0L) movieStart = now

        val duration = m.duration().takeIf { it > 0 } ?: 1000
        val relTime = ((now - movieStart) % duration).toInt()
        m.setTime(relTime)

        // Fit inside screen so animation is fully visible (no cropping), with slight margin.
        val scaleX = width.toFloat() / m.width()
        val scaleY = height.toFloat() / m.height()
        val scale = minOf(scaleX, scaleY) * contentScale
        val dx = (width - m.width() * scale) / 2f
        val dy = (height - m.height() * scale) / 2f

        canvas.save()
        canvas.translate(dx, dy)
        canvas.scale(scale, scale)
        m.draw(canvas, 0f, 0f)
        canvas.restore()

        // Keep invalidating so the GIF keeps animating
        invalidate()
    }
}
