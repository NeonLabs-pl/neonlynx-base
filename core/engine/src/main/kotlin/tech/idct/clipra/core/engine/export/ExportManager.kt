package tech.idct.clipra.core.engine.export

import android.content.Context
import android.net.Uri
import android.os.SystemClock
import android.util.Log
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import tech.idct.clipra.core.engine.media.Cutouts
import tech.idct.clipra.core.engine.media.MediaCache
import tech.idct.clipra.core.engine.media.Stabilizer
import tech.idct.clipra.core.engine.media.VoiceCleaner
import tech.idct.clipra.core.engine.render.PauseGate
import tech.idct.clipra.core.model.Project
import tech.idct.clipra.core.model.Srt
import tech.idct.clipra.core.model.export.CaptionMode
import tech.idct.clipra.core.model.export.ExportSettings
import tech.idct.clipra.core.model.export.ExportWork
import tech.idct.clipra.core.model.export.TimeLeft
import java.text.Normalizer
import java.util.concurrent.ConcurrentLinkedQueue
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.roundToInt

/** Where the one export at a time stands. */
sealed interface ExportState {
    data object Idle : ExportState

    data class Running(
        val projectId: String,
        val projectName: String,
        val fileName: String,
        val settings: ExportSettings,
        val width: Int,
        val height: Int,
        val progress: Float,
        val framesTotal: Int,
        val paused: Boolean,
        /** Seconds left at the current pace; null until there is a pace to measure. */
        val secondsLeft: Int?,
    ) : ExportState {
        val framesDone: Int get() = (framesTotal * progress).roundToInt()
    }

    /** The Saved screen's saved state holds it (#433): a new property needs a default. */
    @Serializable
    data class Done(
        val projectId: String,
        val uri: String,
        val fileName: String,
        val sizeBytes: Long,
        val durationUs: Long,
        val settings: ExportSettings,
        val width: Int,
        val height: Int,
        /** The files saved next to the video (#59). */
        val extras: List<SavedExtra> = emptyList(),
        /** Whether the video has captions drawn into it. */
        val captionsBurnedIn: Boolean = false,
        /** Clips the video was made without, because their media couldn't be read (#212). */
        val leftOutClips: Int = 0,
    ) : ExportState

    data class Failed(
        val projectId: String,
        val failure: ExportFailure,
        /**
         * Media3's name for what went wrong ("ERROR_CODE_DECODING_FAILED"), for a "Copy details"
         * on the failure screen (#236). Null when the export failed outside Transformer.
         */
        val errorCodeName: String? = null,
    ) : ExportState
}

/** What the ad rules (M9) listen to. */
enum class ExportEvent { Started, Finished, Failed, Cancelled }

/**
 * Runs exports in the app's scope, so they carry on when the screen goes or the app is in the
 * background (the export service keeps the process alive). One export at a time.
 *
 * Cancel saves nothing (#287): the state is [ExportState.Idle] at once, and the cancelled export
 * deletes every file it has put into MediaStore. It writes no state, event or progress after the
 * cancel, not even when a step of it fails then. A new export starts its work only once every
 * cancelled one before it has ended, and one cancelled while it waits starts nothing, so two
 * exports never share the render's cache file.
 */
@Singleton
class ExportManager internal constructor(
    private val steps: ExportSteps,
    private val scope: CoroutineScope,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        cache: MediaCache,
        voices: VoiceCleaner,
        cutouts: Cutouts,
        stabilizer: Stabilizer,
    ) : this(
        DefaultExportSteps(context, cache, voices, cutouts, stabilizer),
        CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
    )

    private val mutableState = MutableStateFlow<ExportState>(ExportState.Idle)
    private val mutableEvents = MutableSharedFlow<ExportEvent>(extraBufferCapacity = 8)
    private val progressVisible = MutableStateFlow(false)
    private var job: Job? = null
    private var gate = PauseGate()
    private var runningMs = 0L
    private var resumedAt = 0L

    /** Whether the clock (see [onProgress]) has started for the running export. */
    private var clockStarted = false
    private var timeLeft: TimeLeft? = null

    val state: StateFlow<ExportState> = mutableState.asStateFlow()
    val events: SharedFlow<ExportEvent> = mutableEvents.asSharedFlow()

    /** Whether the progress screen is on screen; the ad rules need to know (M9). */
    val progressScreenVisible: StateFlow<Boolean> = progressVisible.asStateFlow()

    fun setProgressScreenVisible(visible: Boolean) {
        progressVisible.value = visible
    }

    fun start(project: Project, settings: ExportSettings) {
        if (mutableState.value is ExportState.Running) return
        val size = settings.outputSize(project)
        val running = ExportState.Running(
            projectId = project.id,
            projectName = project.name,
            fileName = fileName(project.name),
            settings = settings,
            width = size.width,
            height = size.height,
            progress = 0f,
            framesTotal = (project.durationUs * settings.frameRate.fps / 1_000_000).toInt(),
            paused = false,
            secondsLeft = null,
        )
        mutableState.value = running
        mutableEvents.tryEmit(ExportEvent.Started)
        val gate = PauseGate().also { this.gate = it }
        runningMs = 0
        resumedAt = SystemClock.elapsedRealtime()
        clockStarted = false
        // Time left follows the work, not the time: a 4K stretch is slower than photos (#183).
        timeLeft = TimeLeft(ExportWork(project, size)::share)
        val previous = job
        job = scope.launch {
            // A cancelled export may still be ending; it deletes the cache file when it does. The
            // wait outlives a cancel of this export, or the next one would wait for this one only.
            withContext(NonCancellable) { previous?.join() }
            // Cancelled while it waited: start nothing.
            ensureActive()
            // What this export has put into MediaStore, for a cancel to delete.
            val inserted = ConcurrentLinkedQueue<Uri>()
            try {
                val rendered = steps.render(project, settings, gate) { progress ->
                    // Once cancelled, the state may be the next export's.
                    if (isActive) onProgress(progress)
                }
                val size = rendered.file.length()
                val uri: Uri
                val name: String
                val saved: List<SavedExtra>
                try {
                    uri = steps.publish(
                        rendered.file,
                        running.fileName,
                        inserted = { inserted.add(it) },
                        deleted = { inserted.remove(it) },
                    )
                    // MediaStore adds a number when the name is taken; the extras follow it.
                    name = steps.displayName(uri) ?: running.fileName
                    saved = steps.saveExtras(
                        project,
                        settings,
                        rendered.file,
                        name.substringBeforeLast('.'),
                        inserted = { inserted.add(it) },
                        deleted = { inserted.remove(it) },
                    )
                } finally {
                    rendered.file.delete()
                }
                ensureActive()
                mutableState.value = ExportState.Done(
                    projectId = project.id,
                    uri = uri.toString(),
                    fileName = name,
                    sizeBytes = size,
                    durationUs = project.durationUs,
                    settings = settings,
                    width = rendered.width,
                    height = rendered.height,
                    extras = saved,
                    captionsBurnedIn = settings.captions == CaptionMode.BurnIn &&
                        Srt.cues(project).isNotEmpty(),
                    leftOutClips = rendered.leftOutClips,
                )
                mutableEvents.tryEmit(ExportEvent.Finished)
            } catch (e: Exception) {
                // A step that fails after the cancel: the export was cancelled, not failed.
                ensureActive()
                when (e) {
                    is CancellationException -> throw e
                    is ExportFailedException -> fail(project.id, e.failure, e)
                    else -> fail(project.id, ExportFailure.Other, e)
                }
            } finally {
                if (!isActive) withContext(NonCancellable) { delete(inserted) }
            }
        }
    }

    /** Deletes the files of a cancelled export from MediaStore, each on its own. */
    private suspend fun delete(inserted: Collection<Uri>) {
        for (uri in inserted) {
            try {
                steps.delete(uri)
            } catch (e: Exception) {
                Log.w(TAG, "Couldn't delete $uri of a cancelled export", e)
            }
        }
    }

    /**
     * Shows [failure] and logs [error] with its causes (#236). The screen only says what kind of
     * failure it was; without the log, an export that fails on a phone nobody here has can't be
     * traced. Media3's messages may name a clip's URI, which stays on the phone like the
     * importer's log lines.
     */
    private fun fail(projectId: String, failure: ExportFailure, error: Exception) {
        val codeName = ExportErrors.codeName(error)
        Log.w(TAG, ExportErrors.message(failure, codeName), error)
        mutableState.value = ExportState.Failed(projectId, failure, codeName)
        mutableEvents.tryEmit(ExportEvent.Failed)
    }

    fun pause() {
        val running = mutableState.value as? ExportState.Running ?: return
        if (running.paused) return
        gate.close()
        runningMs += SystemClock.elapsedRealtime() - resumedAt
        mutableState.value = running.copy(paused = true)
    }

    fun resume() {
        val running = mutableState.value as? ExportState.Running ?: return
        if (!running.paused) return
        resumedAt = SystemClock.elapsedRealtime()
        gate.open()
        mutableState.value = running.copy(paused = false)
    }

    fun cancel() {
        if (mutableState.value !is ExportState.Running) return
        job?.cancel()
        gate.open()
        mutableState.value = ExportState.Idle
        mutableEvents.tryEmit(ExportEvent.Cancelled)
    }

    /** Clears a finished or failed export once it has been shown. */
    fun dismiss() {
        if (mutableState.value !is ExportState.Running) mutableState.value = ExportState.Idle
    }

    /**
     * The render's first progress starts the time-left clock (#319): neither the wait for a
     * cancelled export nor the preparation `render` does first (voices, masks, the
     * stabilization analysis, sound copies) is render time. A pause before that closes the gate,
     * which holds the preparation (#323), and leaves the clock alone; the clock itself starts
     * here, or at the resume when the export is paused when the first progress comes.
     */
    private fun onProgress(progress: Float) {
        if (!clockStarted) {
            clockStarted = true
            runningMs = 0
            resumedAt = SystemClock.elapsedRealtime()
        }
        mutableState.update { state ->
            val running = state as? ExportState.Running ?: return@update state
            if (running.paused) return@update running
            val elapsedMs = runningMs + SystemClock.elapsedRealtime() - resumedAt
            val left = timeLeft?.update(elapsedMs, progress)
            running.copy(progress = progress, secondsLeft = left)
        }
    }

    companion object {
        private const val TAG = "ExportManager"

        /** "lisbon-weekend.mp4": the project name as a file name; MediaStore adds a number if taken. */
        fun fileName(projectName: String): String = baseName(projectName) + ".mp4"

        /** "lisbon-weekend": the project name as the start of a file name. */
        fun baseName(projectName: String): String {
            // "ł" has no decomposition, so it is mapped by hand.
            val latin = projectName.replace('ł', 'l').replace('Ł', 'L')
            val plain = Normalizer.normalize(
                latin,
                Normalizer.Form.NFD,
            ).replace(Regex("\\p{M}"), "")
            val slug = plain.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(60)
            return slug.ifEmpty { "clipra" }
        }
    }
}
