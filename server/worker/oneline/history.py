import os
import sqlite3
import stat
from contextlib import closing
from datetime import datetime, timezone
from pathlib import Path


def save_practice(request_id: str, original: str, recommendation: str) -> None:
    default = Path.home() / "Library/Application Support/Voice History/oneline.sqlite3"
    path = Path(os.environ.get("ONELINE_HISTORY_FILE", default)).expanduser()
    path.parent.mkdir(parents=True, exist_ok=True, mode=0o700)
    with open(path, "ab", opener=lambda name, flags: os.open(name, flags | os.O_NOFOLLOW, 0o600)) as file:
        info = os.fstat(file.fileno())
        if not stat.S_ISREG(info.st_mode) or info.st_mode & 0o077:
            raise PermissionError("OneLine history must be a private file")

    with closing(sqlite3.connect(path, timeout=1.0)) as db, db:
        db.execute("""CREATE TABLE IF NOT EXISTS entries (
            id INTEGER PRIMARY KEY, turn_key TEXT UNIQUE NOT NULL, recorded_at TEXT NOT NULL,
            input TEXT NOT NULL, output TEXT NOT NULL
        )""")
        db.execute(
            "INSERT INTO entries(turn_key, recorded_at, input, output) VALUES (?, ?, ?, ?) "
            "ON CONFLICT(turn_key) DO NOTHING",
            (request_id, datetime.now(timezone.utc).isoformat(timespec="milliseconds"), original, recommendation),
        )
