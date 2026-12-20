"""Serial protocol for the DM-32UV (see infamy/DM32-Protocol-Spec).

Reads use 0x52, writes use 0x57. Nothing else mutates radio state.
"""
import struct, time
from .image import PAGE, BASE, NPAGES, SENTINEL, SIZE, Image

class LinkError(IOError):
    pass

class Radio:
    def __init__(self, port=None, serial_obj=None, settle=True, log=None):
        if serial_obj is None:
            import serial
            serial_obj = serial.Serial(port, 115200, timeout=5)
        self.s = serial_obj
        self.log = log or (lambda *a: None)
        self.fast = not settle
        if settle:
            time.sleep(0.4); self.s.reset_input_buffer(); time.sleep(0.4)
        self.id_map = None
        self.vframes = {}

    # -- primitives
    def _sleep(self, t):
        if not self.fast:
            time.sleep(t)

    def _rd(self, n, timeout=5):
        self.s.timeout = timeout
        b = self.s.read(n)
        if len(b) != n:
            raise LinkError(f"short read: wanted {n} bytes, got {len(b)} ({bytes(b).hex()})")
        return bytes(b)

    def _tx(self, b, delay=0.05):
        self.s.write(b); self.s.flush(); self._sleep(delay)

    # -- session
    def connect(self):
        r = None
        for attempt in range(4):                  # radio sometimes ignores the first PSEARCH
            self._tx(b"PSEARCH", 0.16)
            try:
                r = self._rd(8, timeout=2)
                break
            except LinkError:
                self.log(f"no reply to PSEARCH (attempt {attempt + 1}), retrying")
                self._sleep(0.5)
                self.s.reset_input_buffer()
        if r is None:
            raise LinkError("no reply from the radio: is it powered on, with the cable connected "
                            "and not stuck in programming mode (power-cycle it)?")
        txt = r[1:].decode("ascii", "replace")
        if r[0] != 6 or not any(k in txt for k in ("DP570", "DM32", "DM-32")):
            raise LinkError(f"unexpected radio identity: {r!r}")
        self.model = r[1:].rstrip(b"\0").decode()
        self._sleep(0.05)
        self._tx(b"PASSSTA"); r = self._rd(3)
        if r[0] != 0x50:
            raise LinkError(f"PASSSTA: {r.hex()}")
        self._sleep(0.05)
        self._tx(b"SYSINFO")
        if self._rd(1) != b"\x06":
            raise LinkError("SYSINFO not ACKed")
        for fid in (1, 3, 4, 5, 0xA, 0xB, 0xE, 0xF):   # 0xE = start-up picture region, 0xF = contacts region; the radio answers V-frames only before PROGRAM
            self.vframes[fid] = self.vframe(fid)
        return self.model

    def vframe(self, fid):
        self._tx(bytes([0x56, 0, 0, 0, fid]))
        h = self._rd(3)
        if h[0] != 0x56 or h[1] != fid:
            raise LinkError(f"bad V-frame header {h.hex()}")
        d = self._rd(h[2]) if h[2] else b""
        self._sleep(0.05)
        return d

    @property
    def firmware(self):
        return self.vframes[1].rstrip(b"\0").decode("ascii", "replace")

    def program(self):
        self._tx(b"\xff\xff\xff\xff\x0cPROGRAM", 0.01)
        if self._rd(1) != b"\x06":
            raise LinkError("PROGRAM not ACKed")
        self._tx(b"\x02", 0.01)
        if self._rd(8) != b"\xff" * 8:
            raise LinkError("mode 02 reply bad")
        self._tx(b"\x06", 0.01)
        if self._rd(1) != b"\x06":
            raise LinkError("programming ACK failed")
        self._sleep(0.01)

    def close(self):
        try:
            self.s.close()      # closing the port is how the radio leaves programming mode
        finally:
            self._sleep(0.4)

    # -- memory
    def read(self, addr, n=PAGE):
        self._tx(b"\x52" + addr.to_bytes(3, "little") + n.to_bytes(2, "little"), 0)
        h = self._rd(6)
        if h[0] != 0x57:
            raise LinkError(f"bad read header {h.hex()}")
        ln = int.from_bytes(h[4:6], "little")
        if ln == 0 or ln > n:
            raise LinkError(f"bad read length {ln}")
        return self._rd(ln, 15)

    def write_page(self, addr, data):
        if len(data) != PAGE:
            raise LinkError("page must be 4096 bytes")
        self._tx(b"\x57" + addr.to_bytes(3, "little") + PAGE.to_bytes(2, "little") + bytes(data), 0)
        r = self._rd(1)
        if r != b"\x06":
            raise LinkError(f"write at 0x{addr:06X} not ACKed (got {r.hex()})")
        self._sleep(0.15)

    def write_block(self, addr, data):
        """Write a 4096- or 2048-byte block (the only sizes known to be used by the vendor software)."""
        if len(data) not in (2048, PAGE):
            raise LinkError("block must be 2048 or 4096 bytes")
        self._tx(b"\x57" + addr.to_bytes(3, "little") + len(data).to_bytes(2, "little") + bytes(data), 0)
        r = self._rd(1)
        if r != b"\x06":
            raise LinkError(f"write at 0x{addr:06X} not ACKed (got {r.hex()})")
        self._sleep(0.15)

    def scan_ids(self, progress=None):
        """Probe +0xFFF of every page -> {logical_id: physical_addr}."""
        m = {}
        for i in range(NPAGES):
            a = BASE + i * PAGE
            b = self.read(a + 0xFFF, 1)[0]
            if b not in (0, 0xFF):
                if b in m:
                    raise LinkError(f"duplicate logical id 0x{b:02X} on radio")
                m[b] = a
            self._sleep(0.005)
        self.id_map = m
        return m

    def read_image(self, progress=None):
        raw = bytearray()
        for i in range(NPAGES):
            raw += self.read(BASE + i * PAGE)
            if progress and i % 10 == 0:
                progress(i, NPAGES)
        if len(raw) != SIZE:
            raise LinkError("incomplete read")
        meta = {"model": self.model, "firmware": self.firmware,
                "build_date": self.vframes[3].decode("ascii", "replace"),
                "codeplug_version": self.vframes[0xB].decode("ascii", "replace")}
        return Image(bytes(raw), meta)
