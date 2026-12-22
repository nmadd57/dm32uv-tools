package dm32.core

import dm32.core.Image.Companion.SENTINEL

/**
 * The safe write paths, shared by every front end (a faithful port of the CLI's write / backup / restore).
 * Every entry point either finishes with each page verified by read-back, or throws; nothing is written
 * before all preflight checks pass. Callers own the radio and must close() it afterwards.
 */
object Writer {
    /** Calibration is never written by an edit. */
    val PROTECTED = setOf(0x02)

    /** Blocks an edit may touch: channels, tx-contact tables, talk groups, settings, rx groups, scan lists, zones, radio ids. */
    val WRITABLE: Set<Int> = (0x12..0x44).toSet() + setOf(0x03, 0x04, 0x06, 0x0A, 0x0F, 0x10, 0x11) + (0x5C..0x64).toSet() + setOf(0x65, 0x66, 0x67)

    class Progress(val step: String, val done: Int, val total: Int)

    /** Offline part of a write: which pages change, and are they allowed to. */
    fun prepareEdits(work: Image, base: Image, force: Boolean = false): List<Image.Change> {
        val changes = work.diff(base)
        if (changes.isEmpty()) throw PlanError("nothing to write: no changes")
        for (c in changes)
            if (c.id in PROTECTED || c.id !in WRITABLE) throw PlanError("refusing to write block 0x${Codec.hex2(c.id)} (not on the writable list)")
        val probs = Codeplug(work).check()
        if (probs.isNotEmpty() && !force) throw PlanError("cross-reference problems (fix them or force):\n" + probs.joinToString("\n"))
        return changes
    }

    /**
     * Connect, verify the radio still matches `base` for every page about to change, write and verify.
     * Returns the radio's firmware string.
     */
    fun writeEdits(r: Radio, changes: List<Image.Change>, base: Image, force: Boolean = false,
                   log: (String) -> Unit = {}, progress: (Progress) -> Unit = {}): String {
        val model = r.connect()
        val fw = r.firmware
        val baseFw = base.meta["firmware"]
        if (!baseFw.isNullOrEmpty() && baseFw != fw && !force)
            throw PlanError("firmware differs from the base read ($baseFw vs $fw); read the radio again")
        r.program()
        log("radio: $model $fw")
        val ids = r.scanIds()
        for (c in changes) {
            if (c.addr == SENTINEL) {
                if (c.id in ids) throw PlanError("block 0x${Codec.hex2(c.id)} already exists on the radio but not in the base read; read again")
            } else if (ids[c.id] != c.addr) {
                throw PlanError("block 0x${Codec.hex2(c.id)} moved on the radio since the base read; read again")
            } else if (!r.read(c.addr).contentEquals(base.page(c.id).bytes()) && !force) {
                throw PlanError("block 0x${Codec.hex2(c.id)} on the radio differs from the base read: read again and redo the edit")
            }
        }
        Transfer.writePages(r, changes, log) { d, t -> progress(Progress("writing", d, t)) }
        return fw
    }

    class Backup(val image: Image, val contacts: ByteArray?, val contactsStart: Int?)

    fun backup(r: Radio, withContacts: Boolean = true, log: (String) -> Unit = {}, progress: (Progress) -> Unit = {}): Backup {
        r.connect()
        r.program()
        val img = r.readImage { d, t -> progress(Progress("reading config", d, t)) }
        if (!withContacts) return Backup(img, null, null)
        val (start, data) = Transfer.readContacts(r, log)
        return Backup(img, data, start)
    }

    class RestorePlan(val changes: List<Image.Change>, val notes: List<String>, val restoreContacts: Boolean)

    /** Restore `bundle` onto the radio. With dryRun nothing is written and the plan is returned. */
    fun restore(r: Radio, bundle: Transfer.Bundle, contacts: Boolean = false, includeCalibration: Boolean = false,
                force: Boolean = false, dryRun: Boolean = true, log: (String) -> Unit = {},
                progress: (Progress) -> Unit = {}): RestorePlan {
        val model = r.connect()
        val man = bundle.manifest
        val bm = man["model"] as? String
        if (!bm.isNullOrEmpty() && bm != model) throw PlanError("backup is for $bm but the radio is $model")
        val bf = man["firmware"] as? String
        if (!bf.isNullOrEmpty() && bf != r.firmware && !force) throw PlanError("backup firmware $bf differs from radio firmware ${r.firmware}; force to override")
        r.program()
        val live = r.readImage { d, t -> progress(Progress("reading radio", d, t)) }
        val (changes, notes) = Transfer.planRestore(bundle.image, live, includeCalibration)
        val withContacts = contacts && bundle.contacts != null && bundle.contactsStart != null
        val plan = RestorePlan(changes, notes, withContacts)
        if (dryRun || (changes.isEmpty() && !withContacts)) return plan
        r.scanIds()
        Transfer.writePages(r, changes, log) { d, t -> progress(Progress("restoring", d, t)) }
        if (withContacts) Transfer.writeContacts(r, bundle.contactsStart!!, bundle.contacts!!, log)
        return plan
    }
}
