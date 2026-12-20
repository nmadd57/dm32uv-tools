import pytest
from dm32 import transfer, vault
from tests.test_dm32 import fresh

PW = "correct horse battery"


def test_round_trip_and_the_file_is_marked_and_not_readable():
    data = bytes(range(256)) * 20
    blob = vault.encrypt(data, PW, iterations=1000)
    assert vault.is_encrypted(blob) and blob[:8] == b"DM32ENC1" and data[:32] not in blob
    assert vault.decrypt(blob, PW) == data


def test_every_encryption_is_different_but_decrypts_the_same():
    a, b = vault.encrypt(b"x" * 50, PW, iterations=1000), vault.encrypt(b"x" * 50, PW, iterations=1000)
    assert a != b and vault.decrypt(a, PW) == vault.decrypt(b, PW)


def test_the_default_cost_is_the_documented_one():
    assert vault.ITERATIONS == 600_000
    blob = vault.encrypt(b"hi", PW)
    assert int.from_bytes(blob[8:12], "big") == 600_000


@pytest.mark.parametrize("bad", ["", "short", "1234567"])
def test_short_passwords_are_refused(bad):
    with pytest.raises(vault.VaultError, match="at least 8"):
        vault.encrypt(b"x", bad, iterations=1000)


def test_a_wrong_password_is_refused():
    with pytest.raises(vault.VaultError, match="wrong password"):
        vault.decrypt(vault.encrypt(b"secret", PW, iterations=1000), PW + "!")


def test_unicode_passwords_are_normalised():
    composed, decomposed = "caf\u00e9-password", "cafe\u0301-password"
    assert vault.decrypt(vault.encrypt(b"x", composed, iterations=1000), decomposed) == b"x"


def test_any_single_flipped_byte_is_detected():
    blob = bytearray(vault.encrypt(b"some backup bytes" * 4, PW, iterations=1000))
    for i in range(len(blob)):
        t = bytearray(blob); t[i] ^= 1
        with pytest.raises(vault.VaultError):
            vault.decrypt(bytes(t), PW)


@pytest.mark.parametrize("cut", [0, 7, 8, 39, 40, 55])
def test_truncated_files_are_refused(cut):
    blob = vault.encrypt(b"x" * 10, PW, iterations=1000)
    with pytest.raises(vault.VaultError):
        vault.decrypt(blob[:cut], PW)


def test_a_plain_file_is_not_mistaken_for_an_encrypted_one():
    with pytest.raises(vault.VaultError, match="not a password-protected"):
        vault.decrypt(b"PK\x03\x04 plain zip", PW)


@pytest.mark.parametrize("iters", [0, 999, 10_000_001, 2**32 - 1])
def test_hostile_iteration_counts_are_refused_before_any_work(iters):
    blob = bytearray(vault.encrypt(b"x", PW, iterations=1000))
    blob[8:12] = iters.to_bytes(4, "big")
    with pytest.raises(vault.VaultError, match="iteration"):
        vault.decrypt(bytes(blob), PW)


def test_a_real_backup_survives_encryption():
    data = transfer.make_bundle(fresh())
    blob = vault.encrypt(data, PW, iterations=1000)
    man, img, _ = transfer.open_bundle(vault.decrypt(blob, PW))
    assert man["format"] == "dm32bak" and img.sha256() == fresh().sha256()


# ------------------------------------------------------------------ command line
import json
from dm32 import cli


def _bundle(tmp_path, contacts=None):
    p = tmp_path / "b.dm32bak"
    p.write_bytes(transfer.make_bundle(fresh(), contacts, 0x400000 if contacts else None))
    return str(p)


def _pwfile(tmp_path, text=PW):
    f = tmp_path / "pw.txt"; f.write_text(text + "\n"); return str(f)


def test_encrypt_inspect_and_decrypt_through_the_cli(tmp_path, capsys):
    plain, enc, back, pw = _bundle(tmp_path), str(tmp_path / "e.dm32bak"), str(tmp_path / "d.dm32bak"), _pwfile(tmp_path)
    cli.main(["bundle-encrypt", plain, "-o", enc, "--password-file", pw])
    assert vault.is_encrypted(open(enc, "rb").read()) and b"config.img" not in open(enc, "rb").read()
    capsys.readouterr()
    cli.main(["bundle-info", enc, "--password-file", pw])
    assert json.loads(capsys.readouterr().out)["format"] == "dm32bak"
    cli.main(["bundle-decrypt", enc, "-o", back, "--password-file", pw])
    assert open(back, "rb").read() == open(plain, "rb").read()


def test_a_wrong_password_exits_without_writing(tmp_path):
    plain, enc = _bundle(tmp_path), str(tmp_path / "e.dm32bak")
    cli.main(["bundle-encrypt", plain, "-o", enc, "--password-file", _pwfile(tmp_path)])
    with pytest.raises(SystemExit, match="wrong password"):
        cli.main(["bundle-info", enc, "--password-file", _pwfile(tmp_path, "not the password")])
    out = str(tmp_path / "x.dm32bak")
    with pytest.raises(SystemExit):
        cli.main(["bundle-decrypt", enc, "-o", out, "--password-file", _pwfile(tmp_path, "not the password")])
    assert not (tmp_path / "x.dm32bak").exists()


def test_the_password_can_come_from_the_environment(tmp_path, capsys, monkeypatch):
    plain, enc = _bundle(tmp_path), str(tmp_path / "e.dm32bak")
    monkeypatch.setenv("DM32_BACKUP_PASSWORD", PW)
    cli.main(["bundle-encrypt", plain, "-o", enc])
    capsys.readouterr()
    cli.main(["bundle-info", enc])
    assert "dm32bak" in capsys.readouterr().out


def test_encrypting_twice_or_decrypting_a_plain_file_is_refused(tmp_path):
    plain, enc, pw = _bundle(tmp_path), str(tmp_path / "e.dm32bak"), _pwfile(tmp_path)
    cli.main(["bundle-encrypt", plain, "-o", enc, "--password-file", pw])
    with pytest.raises(SystemExit, match="already password-protected"):
        cli.main(["bundle-encrypt", enc, "-o", str(tmp_path / "f"), "--password-file", pw])
    with pytest.raises(SystemExit, match="not password-protected"):
        cli.main(["bundle-decrypt", plain, "-o", str(tmp_path / "f"), "--password-file", pw])


def test_a_short_password_is_refused_by_the_cli(tmp_path):
    with pytest.raises(SystemExit, match="at least 8"):
        cli.main(["bundle-encrypt", _bundle(tmp_path), "-o", str(tmp_path / "e"), "--password-file", _pwfile(tmp_path, "short")])


def test_garbage_that_only_looks_encrypted_is_refused(tmp_path):
    f = tmp_path / "g.dm32bak"; f.write_bytes(b"DM32ENC1" + b"\x00" * 100)
    with pytest.raises(SystemExit):
        cli.main(["bundle-info", str(f), "--password-file", _pwfile(tmp_path)])


def test_backup_sealing_only_happens_when_asked_for(tmp_path):
    import argparse
    data = transfer.make_bundle(fresh())
    assert cli._seal(argparse.Namespace(encrypt=False), data) == data
    sealed = cli._seal(argparse.Namespace(encrypt=True, password_file=_pwfile(tmp_path)), data)
    assert vault.is_encrypted(sealed) and vault.decrypt(sealed, PW) == data
