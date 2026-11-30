package com.videograb.app.download

import android.content.Context
import android.util.Log
import java.io.File

/**
 * Last check before a video goes to the gallery: it must be an .mp4 file.
 * yt-dlp is already told to deliver MP4; this catches anything that still came out as
 * .webm/.mkv/.ts/.flv/... and converts it with the app's own ffmpeg:
 * first a quick repack (seconds, picture and sound untouched), and only if that fails a re-encode.
 */
object Mp4Fixer {
    private const val TAG = "Mp4Fixer"

    /** Returns the .mp4 file to save (the original when it already is one). */
    fun ensure(context: Context, file: File, audioOnly: Boolean, onStage: (String) -> Unit): File {
        val ext = file.extension.lowercase()
        if (ext == "mp4") return file
        if (audioOnly && ext == "m4a") return file // M4A is the MP4 format for sound only
        val out = File(file.parentFile, file.nameWithoutExtension + ".mp4")
        val input = listOf("-hide_banner", "-loglevel", "error", "-y", "-i", file.absolutePath)
        val maps = if (audioOnly) listOf("-vn", "-map", "0:a:0") else listOf("-map", "0:v:0?", "-map", "0:a:0?")
        val tail = listOf("-movflags", "+faststart", out.absolutePath)
        val attempts = if (audioOnly) listOf(
            listOf("-c:a", "copy"),
            listOf("-c:a", "aac", "-b:a", "192k"),
        ) else listOf(
            listOf("-c", "copy"),
            listOf("-c:v", "copy", "-c:a", "aac", "-b:a", "192k"),
            listOf("-c:v", "libx264", "-preset", "veryfast", "-crf", "22", "-c:a", "aac", "-b:a", "192k"),
            listOf("-c:v", "mpeg4", "-q:v", "3", "-c:a", "aac", "-b:a", "192k"),
        )
        for ((i, codec) in attempts.withIndex()) {
            onStage(if (i == 0) "Making MP4…" else "Converting to MP4 (this can take a while)…")
            if (run(context, input + maps + codec + tail) && out.length() > 0) {
                file.delete()
                return out
            }
            out.delete()
        }
        throw IllegalStateException("Could not turn '${file.name}' into MP4")
    }

    /** Merges MP4 files seamlessly into [outFile]: fast stream copy first, re-encode fallback if codecs differ. */
    fun mergeMp4s(context: Context, inputs: List<File>, outFile: File, onStage: (String) -> Unit): File {
        require(inputs.size >= 2) { "Need at least 2 videos to merge" }
        val clips = inputs.map { MergePlan.info(output(context, listOf("-hide_banner", "-i", it.absolutePath)).second) }
        // Alike clips are copied as they are. Different ones must be converted: a plain copy "works" but plays broken.
        if (MergePlan.alike(clips)) {
            val listFile = File(outFile.parentFile, "concat.txt")
            listFile.writeText(inputs.joinToString("\n") { "file '${it.absolutePath.replace("'", "'\\''")}'" })
            onStage("Merging ${inputs.size} videos…")
            val copyArgs = listOf("-hide_banner", "-loglevel", "error", "-y", "-f", "concat", "-safe", "0", "-i", listFile.absolutePath, "-c", "copy", "-movflags", "+faststart", outFile.absolutePath)
            val ok = run(context, copyArgs) && outFile.length() > 0
            listFile.delete()
            if (ok) return outFile
            outFile.delete()
        }
        onStage("Re-encoding & merging ${inputs.size} videos…")
        val filter = MergePlan.filter(clips) ?: throw IllegalStateException("Could not read the picture size of the first video")
        val inArgs = ArrayList<String>().apply {
            add("-hide_banner"); add("-loglevel"); add("error"); add("-y")
            inputs.forEach { add("-i"); add(it.absolutePath) }
        }
        val encArgs = inArgs + listOf("-filter_complex", filter, "-map", "[v]", "-map", "[a]", "-c:v", "libx264", "-preset", "veryfast", "-crf", "22", "-c:a", "aac", "-b:a", "192k", "-movflags", "+faststart", outFile.absolutePath)
        if (run(context, encArgs) && outFile.length() > 0) return outFile
        outFile.delete()
        throw IllegalStateException("Could not merge ${inputs.size} videos")
    }

    /** Runs the ffmpeg that comes with the download engine, set up the same way the engine runs it. */
    private fun run(context: Context, args: List<String>): Boolean = output(context, args).first == 0

    /** Exit code and everything ffmpeg printed. */
    private fun output(context: Context, args: List<String>): Pair<Int, String> {
        val bin = File(context.applicationInfo.nativeLibraryDir, "libffmpeg.so")
        val pkgs = File(context.noBackupFilesDir, "youtubedl-android/packages")
        val libs = listOf("python", "ffmpeg", "aria2c").joinToString(":") { File(pkgs, "$it/usr/lib").absolutePath }
        return try {
            val pb = ProcessBuilder(listOf(bin.absolutePath) + args).redirectErrorStream(true)
            pb.environment()["LD_LIBRARY_PATH"] = libs
            val p = pb.start()
            val log = p.inputStream.bufferedReader().readText()
            val code = p.waitFor()
            // "-i file" alone only asks about the file, and ffmpeg calls that an error
            if (code != 0 && "-y" in args) Log.w(TAG, "ffmpeg exit $code: ${log.takeLast(500)}")
            code to log
        } catch (e: Exception) {
            Log.w(TAG, "ffmpeg failed", e)
            -1 to ""
        }
    }
}
