package dm32.core

import dm32.core.Image.Companion.SENTINEL

/**
 * A long-lived programming session for "live" editing: the radio is connected once, then each edit is written
 * as soon as it is made. Only changed blocks are written, each verified by read-back, with the same rules as
 * [Writer.prepareEdits] / [Writer.writeEdits]. The session tracks what the radio now holds (`current`), so
 * no re-read is needed between edits. If a write fails, the session is dead: `current` stays at the last
 * state known to be on the radio, and the caller should read the radio again.
 */
class LiveSession private constructor(private val radio: Radio, base: Image, private val log: (String) -> Unit) {
    var current: Image = base
        private set
    var alive = true
        private set

    companion object {
        /** Connect, enter programming mode and check the radio still has exactly the layout of `base`. */
        fun open(r: Radio, base: Image, force: Boolean = false, log: (String) -> Unit = {}): LiveSession {
            val model = r.connect()
            val fw = r.firmware
            val baseFw = base.meta["firmware"]
            if (!baseFw.isNullOrEmpty() && baseFw != fw && !force)
                throw PlanError("firmware differs from the last read ($baseFw vs $fw); read the radio again")
            r.program()
            val ids = r.scanIds()
            if (ids != base.addr) throw PlanError("the radio's layout changed since it was read; read it again")
            log("live session open: $model $fw")
            return LiveSession(r, Image(base.raw, base.meta), log)
        }
    }

    /**
     * Write whatever `work` changes relative to the current state. Returns the ids of the blocks written
     * (empty if nothing changed).
     */
    fun push(work: Image, progress: (Int, Int) -> Unit = { _, _ -> }): List<Int> {
        if (!alive) throw PlanError("the live session has ended; read the radio again")
        if (work.diff(current).isEmpty()) return emptyList()
        val changes = Writer.prepareEdits(work, current)
        if (changes.any { it.addr == SENTINEL })
            throw PlanError("this edit needs a block the radio does not have yet; use Review & write instead")
        try {
            for (c in changes)
                if (!radio.read(c.addr).contentEquals(current.page(c.id).bytes()))
                    throw PlanError("block 0x${Codec.hex2(c.id)} on the radio differs from the last read; read it again")
            Transfer.writePages(radio, changes, log, progress)
        } catch (e: Exception) {
            alive = false
            throw e
        }
        current = Image(work.raw, work.meta)
        return changes.map { it.id }
    }

    fun close() {
        alive = false
        radio.close()
    }
}
