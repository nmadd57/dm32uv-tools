"""A software DM-32UV for testing the read/write path without hardware.

Implements just enough of the protocol to talk to dm32.link.Radio, including
page allocation for writes to the 0xFFF001 sentinel address.
"""
from .image import PAGE, BASE, NPAGES, SENTINEL

CONTACT_BASE = 0x278000
BOOT_BASE, BOOT_SIZE = 0x150000, 0x26000


class SimSerial:
    def __init__(self, raw, firmware=b"DM32.NRF.01.049", fail_write_at=None, contacts=None):
        self.mem = bytearray(raw)
        self.fw = firmware
        self.out = bytearray()
        self.inp = bytearray()
        self.timeout = 5
        self.writes = []                # (addr, id) log
        self.fail_write_at = fail_write_at
        self.programming = False
        self.contacts = bytearray(contacts if contacts is not None else self._default_contacts())
        self.boot = bytearray(self._default_boot())

    @staticmethod
    def _default_boot():
        """A smooth little-endian BGR565 gradient picture plus a recognisable 2 KB tail."""
        b = bytearray()
        for y in range(320):
            for x in range(240):
                r5, g6, b5 = x * 31 // 239, y * 63 // 319, (x + y) * 31 // 558
                b += ((b5 << 11) | (g6 << 5) | r5).to_bytes(2, "little")
        return bytes(b) + bytes((i * 7) & 0xFF for i in range(BOOT_SIZE - len(b)))

    @staticmethod
    def _default_contacts():
        b = bytearray(b"\xff" * PAGE)
        b[0:4] = (2).to_bytes(4, "little")
        for i, nm in enumerate((b"Alice", b"Bob")):
            o = 0x10 + i * 0x5C
            b[o:o + 16] = nm + b"\x00" + b"\xff" * (15 - len(nm))
            b[o + 16:o + 19] = (3100 + i).to_bytes(3, "little")
        return b

    def reset_input_buffer(self): self.out.clear()
    def flush(self): pass
    def close(self): self.programming = False

    def read(self, n):
        b = bytes(self.out[:n]); del self.out[:n]
        return b

    def _vframe(self, fid):
        d = {1: self.fw, 3: b"2022-06-27", 4: b"D1.01.01.004", 5: b"R1.00.01.001",
             0xB: b"C1.00.01.001", 0xA: bytes.fromhex("00100000ff8f0c00"),
             0xF: bytes.fromhex("00802700ffbf6d00"), 0xE: bytes.fromhex("00001500ff5f1700")}.get(fid, b"")
        if self.programming: d = b""      # like the real radio: V-frames are only answered before PROGRAM
        return bytes([0x56, fid, len(d)]) + d

    def write(self, data):
        self.inp += data
        while self.inp:
            b = bytes(self.inp)
            if b.startswith(b"PSEARCH"):    del self.inp[:7]; self.programming = False; self.out += b"\x06DP570UV"
            elif b.startswith(b"PASSSTA"):  del self.inp[:7]; self.out += b"\x50\x00\x00"
            elif b.startswith(b"SYSINFO"):  del self.inp[:7]; self.out += b"\x06"
            elif b[0] == 0x56 and len(b) >= 5:
                del self.inp[:5]; self.out += self._vframe(b[4])
            elif b.startswith(b"\xff\xff\xff\xff\x0cPROGRAM"):
                del self.inp[:12]; self.out += b"\x06"
            elif b[0] == 0x02 and len(b) == 1: self.inp.clear(); self.out += b"\xff" * 8
            elif b[0] == 0x06 and len(b) == 1: self.inp.clear(); self.out += b"\x06"; self.programming = True
            elif b[0] == 0x52 and len(b) >= 6:
                a = int.from_bytes(b[1:4], "little"); n = int.from_bytes(b[4:6], "little")
                del self.inp[:6]
                if a == SENTINEL:
                    data_ = bytes(PAGE)
                elif BOOT_BASE <= a < BOOT_BASE + BOOT_SIZE:
                    o = a - BOOT_BASE
                    data_ = bytes(self.boot[o:o + n]).ljust(n, b"\xff")
                elif a >= CONTACT_BASE:
                    o = a - CONTACT_BASE
                    data_ = bytes(self.contacts[o:o + n]).ljust(n, b"\xff")
                else:
                    o = a - BASE
                    data_ = bytes(self.mem[o:o + n])
                self.out += b"\x57" + a.to_bytes(3, "little") + n.to_bytes(2, "little") + data_[:n]
            elif b[0] == 0x57 and len(b) >= 6 and BOOT_BASE <= int.from_bytes(b[1:4], "little") < BOOT_BASE + BOOT_SIZE:
                a = int.from_bytes(b[1:4], "little"); n = int.from_bytes(b[4:6], "little")
                if len(b) < 6 + n: return
                del self.inp[:6 + n]
                if self.fail_write_at is not None and len(self.writes) >= self.fail_write_at:
                    self.out += b"\x15"; continue
                o = a - BOOT_BASE
                self.boot[o:o + n] = b[6:6 + n]
                self.writes.append((a, "boot")); self.out += b"\x06"
            elif b[0] == 0x57 and len(b) >= 4102:
                a = int.from_bytes(b[1:4], "little"); payload = b[6:4102]
                del self.inp[:4102]
                if self.fail_write_at is not None and len(self.writes) >= self.fail_write_at:
                    self.out += b"\x15"; continue
                pid = payload[0xFFF]
                if a >= CONTACT_BASE and a != SENTINEL:
                    o = a - CONTACT_BASE
                    self.contacts[o:o + PAGE] = payload.ljust(PAGE, b"\xff") if o + PAGE <= len(self.contacts) else payload
                    self.contacts.extend(b"\xff" * max(0, o + PAGE - len(self.contacts)))
                    self.writes.append((a, "contacts")); self.out += b"\x06"; continue
                if a == SENTINEL:                      # allocate a free page
                    free = [i for i in range(NPAGES) if self.mem[i * PAGE + 0xFFF] in (0, 0xFF)]
                    a = BASE + free[0] * PAGE
                self.mem[a - BASE:a - BASE + PAGE] = payload
                self.writes.append((a, pid))
                self.out += b"\x06"
            else:
                return                                  # wait for more bytes
