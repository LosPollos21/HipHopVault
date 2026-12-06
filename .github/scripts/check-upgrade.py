"""Install the baseline debug APK, seed its real database, then upgrade in place."""
import json
from pathlib import Path
import sqlite3
import subprocess
import sys
import tempfile
import time

PACKAGE = "de.vault.hiphop.vault20"
ACTIVITY = PACKAGE + "/de.vault.hiphop.next.MainActivity"
DATABASE = "databases/vault20.db"
ALBUM = {"artist": "Upgrade Fixture", "title": "Collection preserved", "notes": "Keep"}
JOB = ("Upgrade Fixture", "Collection preserved", "retry", 2, '{"year":"1994"}')


def adb(*args, **kwargs):
    return subprocess.run(("adb", *args), check=True, **kwargs)


def copy_database(directory):
    database = directory / "vault20.db"
    with database.open("wb") as target:
        adb("exec-out", "run-as", PACKAGE, "cat", DATABASE, stdout=target)
    wal = subprocess.run(
        ("adb", "exec-out", "run-as", PACKAGE, "sh", "-c",
         f"'if [ -f {DATABASE}-wal ]; then cat {DATABASE}-wal; fi'"),
        check=True, capture_output=True,
    ).stdout
    if wal:
        (directory / "vault20.db-wal").write_bytes(wal)
    return database


adb("install", sys.argv[1])
adb("shell", "am", "start", "-W", "-n", ACTIVITY)
for _ in range(40):
    if subprocess.run(("adb", "shell", "run-as", PACKAGE, "test", "-s", DATABASE),
                      stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL).returncode == 0:
        break
    time.sleep(0.25)
else:
    raise RuntimeError("The baseline app did not create its database")
adb("shell", "am", "force-stop", PACKAGE)

with tempfile.TemporaryDirectory() as seed, tempfile.TemporaryDirectory() as result:
    database = copy_database(Path(seed))
    with sqlite3.connect(database) as db:
        db.execute("PRAGMA journal_mode=DELETE")
        album_id = db.execute(
            "INSERT INTO albums(album_key,edition_key,json) VALUES (?,?,?)",
            ("upgrade album", "upgrade edition", json.dumps(ALBUM)),
        ).lastrowid
        db.execute(
            "INSERT INTO jobs(album_id,artist,title,status,attempts,partial,active_key,updated) "
            "VALUES (?,?,?,?,?,?,?,?)", (album_id, *JOB, "upgrade fixture", 1),
        )
    adb("shell", "run-as", PACKAGE, "rm", "-f", DATABASE + "-wal", DATABASE + "-shm")
    with database.open("rb") as source:
        adb("shell", "-T", "run-as", PACKAGE, "sh", "-c", f"'cat > {DATABASE}'", stdin=source)
    adb("install", "-r", sys.argv[2])
    with sqlite3.connect(copy_database(Path(result))) as db:
        assert json.loads(db.execute("SELECT json FROM albums WHERE id=?", (album_id,)).fetchone()[0]) == ALBUM
        assert db.execute(
            "SELECT artist,title,status,attempts,partial FROM jobs WHERE album_id=?", (album_id,)
        ).fetchone() == JOB
    print("In-place Android upgrade preserved the seeded album and retry state.")
# Remaining instrumentation starts from a clean installation.
adb("uninstall", PACKAGE)
