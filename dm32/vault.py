"""Password protection for backup files ("dm32enc" container).

The whole backup bundle (a zip, see transfer.make_bundle) is encrypted as one piece, so everything that reads a
bundle keeps working once it has been decrypted. Layout, all integers big-endian:

    8 bytes   magic  "DM32ENC1"
    4 bytes   PBKDF2 iteration count
    16 bytes  random salt
    12 bytes  random AES-GCM nonce
    n + 16    AES-256-GCM ciphertext and tag; the 36 header bytes are authenticated as associated data

The key is PBKDF2-HMAC-SHA256(NFC-normalised UTF-8 password, salt, iterations) truncated to 32 bytes. A wrong
password and a damaged file both fail the tag check, so they cannot be told apart.
This protects a backup file at rest. It does not protect a password that is weak or reused, and it does not
hide that the file is a radio backup (the magic is in the clear).
"""
import hashlib, os, struct, unicodedata

MAGIC = b"DM32ENC1"
ITERATIONS = 600_000
MIN_ITERATIONS, MAX_ITERATIONS = 1_000, 10_000_000      # accepted when reading; the cap stops a hostile file stalling us
MIN_PASSWORD = 8
HEADER = 8 + 4 + 16 + 12


class VaultError(ValueError):
    pass


def is_encrypted(data):
    return bytes(data[:8]) == MAGIC


def _key(password, salt, iterations):
    return hashlib.pbkdf2_hmac("sha256", unicodedata.normalize("NFC", password).encode("utf-8"), salt, iterations, 32)


def _aesgcm():
    try:
        from cryptography.hazmat.primitives.ciphers.aead import AESGCM
    except ImportError:
        raise VaultError("encrypting needs the 'cryptography' package (pip install cryptography)")
    return AESGCM


def encrypt(data, password, *, iterations=ITERATIONS, salt=None, nonce=None):
    """Encrypt `data`. salt and nonce are random unless given (only the golden-vector generator gives them)."""
    if len(password) < MIN_PASSWORD:
        raise VaultError(f"the password needs at least {MIN_PASSWORD} characters")
    if not MIN_ITERATIONS <= iterations <= MAX_ITERATIONS:
        raise VaultError("iteration count out of range")
    salt = os.urandom(16) if salt is None else salt
    nonce = os.urandom(12) if nonce is None else nonce
    header = MAGIC + struct.pack(">I", iterations) + salt + nonce
    return header + _aesgcm()(_key(password, salt, iterations)).encrypt(nonce, bytes(data), header)


def decrypt(blob, password):
    blob = bytes(blob)
    if not is_encrypted(blob):
        raise VaultError("this is not a password-protected backup")
    if len(blob) < HEADER + 16:
        raise VaultError("the backup file is truncated")
    iterations = struct.unpack(">I", blob[8:12])[0]
    if not MIN_ITERATIONS <= iterations <= MAX_ITERATIONS:
        raise VaultError("the backup file is damaged (bad iteration count)")
    salt, nonce, header = blob[12:28], blob[28:40], blob[:HEADER]
    try:
        return _aesgcm()(_key(password, salt, iterations)).decrypt(nonce, blob[HEADER:], header)
    except VaultError:
        raise
    except Exception:
        raise VaultError("wrong password, or the backup file is damaged")
