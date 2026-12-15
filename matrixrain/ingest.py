# SPDX-License-Identifier: GPL-3.0-or-later
"""Populates the SQLite headline database that text/feed.py reads from.

Run periodically (see macos/com.egor.matrixrain-ingest.plist) — each run pulls
titles from the RSS feeds configured under [ingest] in config.toml, tags each
with its language, and upserts them into the db. text/feed.py already handles
"no database" / "empty database" by falling back to fallback_en/fallback_ru,
so this can safely run in the background without the app needing a restart —
Feed._refresh() re-queries the db on its own schedule ([feed] refresh_seconds).

The "personal" source reads status reports your other My Scripts automations
already write via report.py's write_report() (reports/*.json — script name,
timestamp, one-line summary, no secrets in there) and turns each into a
headline. Off by default ([ingest] personal_enabled = false) since it's your
own operational data, not public news.
"""

import sqlite3
import ssl
import sys
import time
from pathlib import Path

import certifi
import feedparser

from . import config as config_mod

# report.py lives at the root of My Scripts, which — now that this project is
# nested inside it — is simply our own parent directory.
MY_SCRIPTS_ROOT = Path("/Users/EgorGusev/Documents/My Scripts")

# python.org's macOS builds don't link the system CA store, so plain HTTPS
# fails with CERTIFICATE_VERIFY_FAILED — point the default context at
# certifi's bundle instead (feedparser opens URLs via urllib under the hood).
ssl._create_default_https_context = lambda: ssl.create_default_context(cafile=certifi.where())

SCHEMA = """
CREATE TABLE IF NOT EXISTS posts (
    title TEXT NOT NULL,
    created_at TEXT NOT NULL,
    language TEXT NOT NULL,
    UNIQUE(title, language)
)
"""


def _db_path(cfg) -> Path:
    # cfg.path() anchors relative paths at PROJECT_ROOT — must match how
    # text/feed.py resolves [feed] db, or a relative ingest.db/feed.db value
    # would make the writer and reader silently use different files.
    path = cfg.path("ingest.db") if cfg.get("ingest.db") else \
        Path("~/.local/share/matrix-rain/headlines.db").expanduser()
    path.parent.mkdir(parents=True, exist_ok=True)
    return path


def _fetch_rss(url: str, language: str):
    parsed = feedparser.parse(url)
    if parsed.bozo and not parsed.entries:
        print(f"ingest: failed to parse {url}: {parsed.bozo_exception}", file=sys.stderr)
        return
    for entry in parsed.entries:
        title = (getattr(entry, "title", "") or "").strip()
        if not title:
            continue
        stamp = entry.get("published_parsed") or entry.get("updated_parsed")
        created_at = (time.strftime("%Y-%m-%d %H:%M:%S", stamp) if stamp
                     else time.strftime("%Y-%m-%d %H:%M:%S", time.gmtime()))
        yield title, created_at, language


def _fetch_personal(language: str):
    sys.path.insert(0, str(MY_SCRIPTS_ROOT))
    from report import read_all_reports  # My Scripts' shared reporting module

    for report in read_all_reports():
        summary = (report.get("summary") or "").strip()
        script = (report.get("script") or "").strip()
        if not summary or not script:
            continue
        title = f"{script}: {summary}"
        created_at = report.get("timestamp") or time.strftime("%Y-%m-%d %H:%M:%S", time.gmtime())
        yield title, created_at, language


# Reuses the "Telegram Exporter Portable" tool's own API credentials (same My
# Scripts folder, same Telegram account) instead of registering a separate
# app — one my.telegram.org app is enough. Never writes to that tool's own
# config or session file; ingest.py keeps its own COPY of the session (see
# MEMORY.md for the one-time setup) so the two tools never fight over the
# same SQLite-backed session file if both happen to run at once.
TELEGRAM_EXPORTER_CONFIG = MY_SCRIPTS_ROOT / "Telegram Exporter Portable" / "config.json"
TELEGRAM_SESSION = Path("~/.local/share/matrix-rain/telegram.session").expanduser()


def _telegram_creds() -> tuple[int, str]:
    import json
    tg = json.loads(TELEGRAM_EXPORTER_CONFIG.read_text(encoding="utf-8"))["telegram"]
    return int(tg["api_id"]), tg["api_hash"]


def _fetch_telegram_channel(client, channel: str, language: str, limit: int):
    """Recent messages from one public channel the account can already see —
    a bot can't do this (it'd need to be added as an admin to every channel),
    but a regular logged-in client can read any public channel like a human
    scrolling it."""
    for msg in client.iter_messages(channel, limit=limit):
        text = (msg.message or "").strip()
        if not text:
            continue
        title = text.splitlines()[0][:200]  # first line only, headline-length
        created_at = msg.date.strftime("%Y-%m-%d %H:%M:%S")  # Telethon gives UTC
        yield title, created_at, language


def main():
    cfg = config_mod.load()
    db_path = _db_path(cfg)
    con = sqlite3.connect(db_path)
    try:
        con.execute(SCHEMA)

        feeds = ([(url, "en") for url in cfg.get("ingest.rss_feeds_en", [])]
                 + [(url, "ru") for url in cfg.get("ingest.rss_feeds_ru", [])])
        inserted = 0
        for url, language in feeds:
            rows = list(_fetch_rss(url, language))
            before = con.total_changes  # total_changes is cumulative for the whole
            con.executemany(              # connection, not per-statement — diff it
                "INSERT OR IGNORE INTO posts (title, created_at, language) VALUES (?, ?, ?)",
                rows,
            )
            inserted += con.total_changes - before
            print(f"ingest: {url} -> {len(rows)} entries", flush=True)
        con.commit()  # RSS rows survive even if the personal source below fails

        if bool(cfg.get("ingest.personal_enabled", False)):
            language = str(cfg.get("ingest.personal_language", "ru"))
            try:
                rows = list(_fetch_personal(language))
            except Exception as e:
                print(f"ingest: personal source failed: {e}", file=sys.stderr, flush=True)
                rows = []
            before = con.total_changes
            con.executemany(
                "INSERT OR IGNORE INTO posts (title, created_at, language) VALUES (?, ?, ?)",
                rows,
            )
            inserted += con.total_changes - before
            print(f"ingest: My Scripts reports -> {len(rows)} entries", flush=True)

        channels = ([(ch, "en") for ch in cfg.get("ingest.telegram_channels_en", [])]
                    + [(ch, "ru") for ch in cfg.get("ingest.telegram_channels_ru", [])])
        if channels:
            limit = int(cfg.get("ingest.telegram_message_limit", 30))
            try:
                from telethon.sync import TelegramClient
                api_id, api_hash = _telegram_creds()
                TELEGRAM_SESSION.parent.mkdir(parents=True, exist_ok=True)
                with TelegramClient(str(TELEGRAM_SESSION), api_id, api_hash) as client:
                    for channel, language in channels:
                        try:
                            rows = list(_fetch_telegram_channel(client, channel, language, limit))
                        except Exception as e:
                            print(f"ingest: telegram @{channel} failed: {e}", file=sys.stderr, flush=True)
                            continue
                        before = con.total_changes
                        con.executemany(
                            "INSERT OR IGNORE INTO posts (title, created_at, language) VALUES (?, ?, ?)",
                            rows,
                        )
                        inserted += con.total_changes - before
                        print(f"ingest: telegram @{channel} -> {len(rows)} entries", flush=True)
            except Exception as e:
                print(f"ingest: telegram setup failed: {e}", file=sys.stderr, flush=True)
            con.commit()

        purge_hours = float(cfg.get("ingest.purge_hours", 48))
        deleted = con.execute(
            "DELETE FROM posts WHERE datetime(created_at) < datetime('now', ?)",
            (f"-{purge_hours:g} hours",),
        ).rowcount
        con.commit()
        print(f"ingest: done, {inserted} new rows, {deleted} purged, db={db_path}", flush=True)
    finally:
        con.close()


if __name__ == "__main__":
    main()
