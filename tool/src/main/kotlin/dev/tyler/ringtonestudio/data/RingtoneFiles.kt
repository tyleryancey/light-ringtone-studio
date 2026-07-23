package dev.tyler.ringtonestudio.data

import com.thelightphone.sdk.LightFileShare
import java.io.File
import java.io.FileOutputStream

private const val RINGTONES_DIR = "ringtones"
private const val MAX_SLUG_LENGTH = 60

// LightFileShare.write() is file.writer() under the hood — hardcoded UTF-8, corrupts binary WAV
// bytes (see CLAUDE.md Phase 0: byteRate=44100 alone contains a 0xAC byte). Writes go straight to
// the same unsandboxed root LightFileProvider serves from instead — SealedLightContext.filesDir
// is a plain java.io.File, and "shared" is LightFileProvider.SHARED_DIR's literal value (a
// private SDK constant, hardcoded here since fileShare.getUri()/exists() below share the same
// root and would break identically if it ever changed). Reads/URIs/existence checks still go
// through fileShare since those are pure string/metadata operations, unaffected by the bug.
class RingtoneFiles(private val filesDir: File, private val fileShare: LightFileShare) {

    fun write(filename: String, bytes: ByteArray) {
        val file = File(filesDir, "shared/$RINGTONES_DIR/$filename")
        file.parentFile?.mkdirs()
        FileOutputStream(file).use { it.write(bytes) }
    }

    fun uriFor(filename: String): String = fileShare.getUri("$RINGTONES_DIR/$filename").toString()

    fun delete(filename: String): Boolean = fileShare.delete("$RINGTONES_DIR/$filename")

    fun exists(filename: String): Boolean = fileShare.exists("$RINGTONES_DIR/$filename")
}

fun slugify(name: String): String {
    val slug = name.lowercase().trim().replace(Regex("[^a-z0-9]+"), "-").trim('-').take(MAX_SLUG_LENGTH).trim('-')
    return slug.ifEmpty { "ringtone" }
}

// Picks a filename for [name] that won't collide under [exists] — a free function (not a
// RingtoneFiles member) so this collision/reuse matrix is pure-JVM testable without a real
// LightFileShare (its constructor needs a Context). [reuse] is this entry's own current
// filename, if it already has one — it's never treated as a collision against itself, so
// keeping (or reverting to) the same name overwrites the same file on re-export instead of
// piling up "-2", "-3", ... every time. Callers should fold in more than raw disk existence
// (see ExportViewModel: a saved entry whose WAV write previously failed still claims its
// filename, so a later, different entry must not be handed the same one).
fun filenameFor(name: String, reuse: String?, exists: (String) -> Boolean): String {
    val base = slugify(name)
    var candidate = "$base.wav"
    var suffix = 2
    while (candidate != reuse && exists(candidate)) {
        candidate = "$base-$suffix.wav"
        suffix++
    }
    return candidate
}
