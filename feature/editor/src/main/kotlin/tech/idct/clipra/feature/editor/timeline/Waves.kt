package tech.idct.clipra.feature.editor.timeline

import android.content.Context
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext
import tech.idct.clipra.core.designsystem.ClipraTheme
import tech.idct.clipra.core.engine.media.MediaCache
import tech.idct.clipra.core.engine.media.ProjectMediaResolver
import tech.idct.clipra.core.engine.media.Waveform
import tech.idct.clipra.core.engine.media.Waveforms
import tech.idct.clipra.core.model.Clip
import tech.idct.clipra.core.model.Project
import tech.idct.clipra.core.model.mediaRangeOf
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.sqrt

/**
 * Waveforms for the timeline (#36), from the media cache, kept in memory while editing. One that an
 * older Clipra made by wrong times is deleted as the project opens (#437): whoever shows it asks
 * again when the media's number in [versions] changes.
 */
class WaveformLoader(private val context: Context, private val cache: MediaCache) {
    private val waves = ConcurrentHashMap<String, Waveform>()
    private val media = ProjectMediaResolver(context, cache, forExport = false, maxImageSide = 0)

    /** How often each media's old files were deleted, by id; 0 for the others. */
    val versions: StateFlow<Map<String, Int>> get() = cache.pictureVersions

    suspend fun waveform(project: Project, mediaId: String): Waveform? {
        val key = "$mediaId/${cache.pictureVersion(mediaId)}"
        waves[key]?.let { return it }
        val asset = project.asset(mediaId) ?: return null
        val wave = withContext(Dispatchers.IO) {
            runCatching { Waveforms.waveform(context, asset, cache, media) }.getOrNull()
        } ?: return null
        waves[key] = wave
        return wave
    }
}

/**
 * A clip's sound as bars along it: the loudest moment of each slice of its media. Until the
 * waveform is ready (it starts at import), a flat line stands in. [muted] greys it out.
 */
@Composable
internal fun SoundWave(
    loader: WaveformLoader?,
    project: Project,
    clip: Clip,
    muted: Boolean,
    modifier: Modifier = Modifier,
) {
    val colors = ClipraTheme.colors
    val color = when {
        muted -> colors.textDisabled
        project.isVoiceover(clip) -> colors.clip.voiceWave
        else -> colors.clip.musicWave
    }
    val source = clip.source
    val version = loader?.versions?.collectAsStateWithLifecycle()?.value?.get(source?.mediaId)
    val wave by produceState<Waveform?>(null, loader, source?.mediaId, version) {
        if (loader != null && source != null) value = loader.waveform(project, source.mediaId)
    }
    Canvas(modifier = modifier.background(colors.background.copy(alpha = 0.62f))) {
        val middle = size.height / 2
        val current = wave
        if (current == null || source == null) {
            drawLine(color, Offset(0f, middle), Offset(size.width, middle), 1.dp.toPx())
            return@Canvas
        }
        val step = 3.dp.toPx()
        val usPerPx = clip.durationUs / size.width
        var x = 0f
        while (x < size.width) {
            // The media under this step, at the clip's speed (#22).
            val media = clip.mediaRangeOf((x * usPerPx).toLong(), ((x + step) * usPerPx).toLong())
            val peak = media?.let { current.peakBetween(it.first, it.last) } ?: 0f
            // A square root lifts quiet speech so it reads at a glance.
            val half = maxOf(0.5f.dp.toPx(), sqrt(peak) * middle)
            drawLine(color, Offset(x, middle - half), Offset(x, middle + half), 2.dp.toPx())
            x += step
        }
    }
}
