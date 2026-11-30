package com.videograb.app.download

/** Decides how to join videos, from what "ffmpeg -i" says about each of them. */
object MergePlan {
    data class Clip(val width: Int, val height: Int, val seconds: Double, val video: String, val audio: String)

    private val duration = Regex("""Duration: (\d+):(\d+):(\d+\.?\d*)""")
    private val video = Regex("""Video: (\w+)[^\n]*?\b([1-9]\d{1,4})x([1-9]\d{1,4})\b""")
    private val audio = Regex("""Audio: (\w+)[^\n]*?(\d+) Hz, ([\w.]+)""")
    // a copy also needs the same profile, pixel format and frame timing, or the joined file's clock breaks
    private val sameForCopy = listOf(
        Regex("""^Video: \w+ \(([^)/]+)\)"""), Regex("""\b(yuvj?[0-9a-z]+|nv12|gbrp[0-9a-z]*)\b"""),
        Regex("""([\d.]+k?) tbr"""), Regex("""([\d.]+k?) tbn"""),
    )

    fun info(log: String): Clip {
        val d = duration.find(log)?.destructured?.let { (h, m, s) -> h.toInt() * 3600 + m.toInt() * 60 + s.toDouble() } ?: 0.0
        val v = video.find(log)
        return Clip(
            width = v?.groupValues?.get(2)?.toInt() ?: 0,
            height = v?.groupValues?.get(3)?.toInt() ?: 0,
            seconds = d,
            video = v?.let { m ->
                val line = log.substring(m.range.first).substringBefore('\n')
                "${m.groupValues[1]} ${m.groupValues[2]}x${m.groupValues[3]} " + sameForCopy.joinToString(" ") { it.find(line)?.groupValues?.get(1) ?: "?" }
            } ?: "",
            audio = audio.find(log)?.let { "${it.groupValues[1]} ${it.groupValues[2]} ${it.groupValues[3]}" } ?: "",
        )
    }

    /** True when the clips can be copied one after another without converting. */
    fun alike(clips: List<Clip>): Boolean = clips.all { it.video == clips[0].video && it.audio == clips[0].audio }

    /** ffmpeg filter converting every clip to the first one's picture size; null when that size is unknown. */
    fun filter(clips: List<Clip>): String? {
        val w = clips[0].width / 2 * 2
        val h = clips[0].height / 2 * 2
        if (w < 2 || h < 2) return null
        val parts = StringBuilder()
        val join = StringBuilder()
        clips.forEachIndexed { i, c ->
            parts.append("[$i:v:0]scale=$w:$h:force_original_aspect_ratio=decrease,pad=$w:$h:(ow-iw)/2:(oh-ih)/2,setsar=1,fps=30,format=yuv420p[v$i];")
            // a clip without sound gets silence as long as itself, so the others keep theirs
            if (c.audio.isNotEmpty()) parts.append("[$i:a:0]aresample=48000,aformat=sample_fmts=fltp:channel_layouts=stereo[a$i];")
            else parts.append("anullsrc=r=48000:cl=stereo,atrim=duration=${c.seconds}[a$i];")
            join.append("[v$i][a$i]")
        }
        return "$parts${join}concat=n=${clips.size}:v=1:a=1[v][a]"
    }
}
