package pl.ekim.fm1_flasher

import android.os.SystemClock

internal enum class RecordColor {
    BLUE, ORANGE, GREEN, PINK;

    fun next() = entries[(ordinal + 1) % entries.size]
}

internal enum class CabinetClip(val count: Int, val frameMillis: Long) {
    WAITING(1, 0), LIGHTS_ON(24, 55), EMPTY(1, 0),
    LOAD(43, 40), SPIN(36, 37), UNLOAD(43, 40), LIGHTS_OUT(18, 55);

    val duration get() = if (this == SPIN) 0 else count * frameMillis
}

internal data class CabinetFrame(val clip: CabinetClip, val color: RecordColor?, val index: Int)

internal data class OutgoingBackup(val unitId: String, val hash: String)

/** A clock-based animation timeline shared across page and USB endpoint changes. */
internal class CabinetMotion(initial: RecordColor) {
    private data class Cue(val clip: CabinetClip, val starts: Long, val color: RecordColor? = null) {
        val ends get() = starts + clip.duration
    }

    private val cues = ArrayDeque<Cue>().apply { add(Cue(CabinetClip.WAITING, 0)) }
    private var current = initial
    private var unconfirmed: OutgoingBackup? = null

    private fun trim(now: Long) {
        while (cues.size > 1 && cues[1].starts <= now) cues.removeFirst()
    }

    private fun append(clip: CabinetClip, now: Long, color: RecordColor? = null) {
        trim(now)
        cues.add(Cue(clip, maxOf(now, cues.last().ends), color))
    }

    @Synchronized
    fun connecting(now: Long) {
        if (cues.last().clip == CabinetClip.WAITING) append(CabinetClip.LIGHTS_ON, now)
    }

    @Synchronized
    fun connected(now: Long, inspected: OutgoingBackup? = null) {
        if (cues.last().clip == CabinetClip.SPIN) return
        connecting(now)
        if (unconfirmed != null && unconfirmed != inspected) {
            if (cues.last().clip != CabinetClip.EMPTY) append(CabinetClip.EMPTY, now)
            return
        }
        unconfirmed = null
        load(now)
    }

    @Synchronized
    fun backupVerified(now: Long, backup: OutgoingBackup) {
        unconfirmed = backup
        if (cues.last().clip == CabinetClip.SPIN) append(CabinetClip.UNLOAD, now, current)
        if (cues.last().clip != CabinetClip.EMPTY) append(CabinetClip.EMPTY, now)
    }

    @Synchronized
    fun flashVerified(now: Long) {
        // The first verified write advances the color. Duplicate events have no effect.
        if (unconfirmed == null) return
        unconfirmed = null
        current = current.next()
        load(now)
    }

    private fun load(now: Long) {
        append(CabinetClip.LOAD, now, current)
        append(CabinetClip.SPIN, now, current)
    }

    @Synchronized
    fun disconnected(now: Long) {
        when (cues.last().clip) {
            CabinetClip.WAITING -> return
            CabinetClip.SPIN -> append(CabinetClip.UNLOAD, now, current)
            else -> Unit
        }
        append(CabinetClip.LIGHTS_OUT, now)
        append(CabinetClip.WAITING, now)
    }

    @Synchronized
    fun standbyTransition(now: Long): CabinetMotion {
        trim(now)
        // Finish the visible sequence without subscribing to future USB or flash events.
        return CabinetMotion(current).also { transition ->
            transition.cues.clear()
            transition.cues.addAll(cues)
            transition.disconnected(now)
        }
    }

    @Synchronized
    fun resumeFromStandby(now: Long, connected: Boolean) {
        cues.clear()
        cues.add(Cue(CabinetClip.WAITING, now))
        if (connected) {
            connecting(now)
            load(now)
        }
    }

    @Synchronized
    fun sample(now: Long, animate: Boolean = true): Pair<CabinetFrame, Boolean> {
        trim(now)
        val cue = if (animate) cues.first() else cues.last()
        val clip = cue.clip
        val elapsed = if (clip.frameMillis == 0L) 0 else (now - cue.starts).coerceAtLeast(0) / clip.frameMillis
        val index = when {
            !animate -> if (clip == CabinetClip.SPIN) 0 else clip.count - 1
            clip == CabinetClip.SPIN -> (elapsed % clip.count).toInt()
            else -> elapsed.coerceAtMost((clip.count - 1).toLong()).toInt()
        }
        val moving = animate && (cues.size > 1 || clip == CabinetClip.SPIN || now < cue.ends)
        return CabinetFrame(clip, cue.color, index) to moving
    }
}

internal object CabinetSession {
    val motion = CabinetMotion(RecordColor.entries.random())

    fun connecting() = motion.connecting(SystemClock.uptimeMillis())
    fun connected(inspected: OutgoingBackup? = null) = motion.connected(SystemClock.uptimeMillis(), inspected)
    fun disconnected() = motion.disconnected(SystemClock.uptimeMillis())
    fun backupVerified(backup: OutgoingBackup) = motion.backupVerified(SystemClock.uptimeMillis(), backup)
    fun flashVerified() = motion.flashVerified(SystemClock.uptimeMillis())
}
