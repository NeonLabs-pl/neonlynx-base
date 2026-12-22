package tech.idct.clipra.feature.captions

import android.content.Context
import android.content.res.Configuration
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import java.io.File
import java.nio.charset.Charset
import java.util.Locale

/**
 * Import .srt through the system file picker (#322): UTF-8, UTF-16 and the usual legacy
 * single-byte encoding of the phone's language, with or without a byte order mark.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [34])
class SrtFilesReadTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private val plCue1 = "Zażółć gęślą jaźń"
    private val plCue2 = "Łódź, środa"

    /** Two cues with Windows line ends, as Save .srt and real tools write. */
    private fun srtText(cue1: String, cue2: String): String =
        "1\r\n00:00:01,000 --> 00:00:02,000\r\n$cue1\r\n\r\n" +
            "2\r\n00:00:03,000 --> 00:00:04,000\r\n$cue2\r\n\r\n"

    private fun file(name: String, bytes: ByteArray): Uri {
        val file = File(context.cacheDir, name).apply { writeBytes(bytes) }
        return Uri.fromFile(file)
    }

    @Test
    @Config(qualifiers = "pl")
    fun windows1250FileUnderThePolishLocale() = runBlocking {
        val bytes = srtText(plCue1, plCue2).toByteArray(Charset.forName("windows-1250"))
        val cues = SrtFiles.read(context, file("probe-1250.srt", bytes))
        assertEquals(listOf(plCue1, plCue2), cues.map { it.text })
    }

    @Test
    fun utf16LeFileWithAMark() = runBlocking {
        val text = srtText(plCue1, plCue2)
        val bytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + text.toByteArray(Charsets.UTF_16LE)
        val cues = SrtFiles.read(context, file("probe-utf16le.srt", bytes))
        assertEquals(listOf(plCue1, plCue2), cues.map { it.text })
    }

    @Test
    fun windows1252FileUnderTheDefaultLocale() = runBlocking {
        // en_US under Robolectric: no qualifiers override, no Central European fallback.
        val cue = "Café, naïve"
        val bytes = "1\r\n00:00:01,000 --> 00:00:02,000\r\n$cue\r\n\r\n"
            .toByteArray(Charset.forName("windows-1252"))
        val cues = SrtFiles.read(context, file("probe-1252.srt", bytes))
        assertEquals(listOf(cue), cues.map { it.text })
    }

    /**
     * The phone's language picks the legacy encoding, not Clipra's own (#337): a Polish phone
     * with Clipra in English still reads Windows-1250. The context is in English, as the
     * application context is on Android 13 and later then. Android 10 reads the system's
     * configuration and 14 the LocaleManager.
     */
    @Test
    @Config(sdk = [29, 34], qualifiers = "pl")
    fun windows1250FileOnAPolishPhoneWithClipraInEnglish() = runBlocking {
        // AppCompat keeps the JVM's default locale at Clipra's language on a phone (#369).
        Locale.setDefault(Locale.ENGLISH)
        val bytes = srtText(plCue1, plCue2).toByteArray(Charset.forName("windows-1250"))
        val cues = SrtFiles.read(context.inLanguage("en"), file("probe-1250-en.srt", bytes))
        assertEquals(listOf(plCue1, plCue2), cues.map { it.text })
    }

    /** And an English phone with Clipra in Polish keeps Windows-1252 (#337). */
    @Test
    @Config(sdk = [29, 34])
    fun windows1252FileOnAnEnglishPhoneWithClipraInPolish() = runBlocking {
        // AppCompat keeps the JVM's default locale at Clipra's language on a phone (#369).
        Locale.setDefault(Locale.forLanguageTag("pl"))
        val cue = "Café, naïve"
        val bytes = "1\r\n00:00:01,000 --> 00:00:02,000\r\n$cue\r\n\r\n"
            .toByteArray(Charset.forName("windows-1252"))
        val cues = SrtFiles.read(context.inLanguage("pl"), file("probe-1252-pl.srt", bytes))
        assertEquals(listOf(cue), cues.map { it.text })
    }

    private fun Context.inLanguage(tag: String): Context = createConfigurationContext(
        Configuration(resources.configuration).apply { setLocale(Locale.forLanguageTag(tag)) },
    )
}
