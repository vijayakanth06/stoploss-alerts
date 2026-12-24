"""Settings come from environment variables or a .env file next to the app."""
from __future__ import annotations
import os
import secrets
from dataclasses import dataclass
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent


def _load_env(path: Path):
    if not path.exists():
        return
    for line in path.read_text().splitlines():
        line = line.strip()
        if line and not line.startswith("#") and "=" in line:
            k, v = line.split("=", 1)
            os.environ.setdefault(k.strip(), v.strip().strip('"').strip("'"))


@dataclass
class Config:
    host: str
    port: int
    data_dir: Path
    token: str
    ntfy_server: str
    ntfy_topic: str
    telegram_token: str
    telegram_chat: str
    tick_seconds: int
    candle_minutes: int
    sources: list
    push_stop_raised: bool

    @classmethod
    def load(cls) -> "Config":
        _load_env(ROOT / ".env")
        e = os.environ.get
        data = Path(e("STOPLOSS_DATA", str(ROOT / "data")))
        data.mkdir(parents=True, exist_ok=True)
        token = e("STOPLOSS_TOKEN", "")
        if not token:
            f = data / "token.txt"
            if not f.exists():
                f.write_text(secrets.token_urlsafe(16))
                f.chmod(0o600)
            token = f.read_text().strip()
        return cls(host=e("STOPLOSS_HOST", "0.0.0.0"), port=int(e("STOPLOSS_PORT", "8787")), data_dir=data, token=token,
                   ntfy_server=e("NTFY_SERVER", "https://ntfy.sh").rstrip("/"), ntfy_topic=e("NTFY_TOPIC", ""),
                   telegram_token=e("TELEGRAM_BOT_TOKEN", ""), telegram_chat=e("TELEGRAM_CHAT_ID", ""),
                   tick_seconds=int(e("TICK_SECONDS", "20")), candle_minutes=int(e("CANDLE_MINUTES", "5")),
                   sources=[s.strip() for s in e("SOURCES", "yahoo,nse,google").split(",") if s.strip()],
                   push_stop_raised=e("PUSH_STOP_RAISED", "0") == "1")
