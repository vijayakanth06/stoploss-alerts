"""Phone alerts through ntfy (free Android app, no account) and, if set up, Telegram."""
from __future__ import annotations
import json
import logging
import urllib.parse
import urllib.request

log = logging.getLogger("stoploss.notify")

PRIORITY = {"stop_hit": 5, "target": 4, "near_stop": 4, "summary": 3, "ipo": 3, "stop_raised": 2, "test": 4}
TAGS = {"stop_hit": "rotating_light", "target": "dart", "near_stop": "warning", "summary": "bar_chart",
        "ipo": "calendar", "stop_raised": "arrow_up", "test": "bell"}


class Notifier:
    def __init__(self, cfg, send=None):
        self.cfg = cfg
        self._send = send or self._http

    @property
    def configured(self) -> bool:
        return bool(self.cfg.ntfy_topic or (self.cfg.telegram_token and self.cfg.telegram_chat))

    def _http(self, url, data: bytes, headers: dict):
        req = urllib.request.Request(url, data=data, headers=headers, method="POST")
        with urllib.request.urlopen(req, timeout=15) as r:
            r.read()

    def send(self, kind: str, title: str, body: str) -> bool:
        ok = False
        if self.cfg.ntfy_topic:
            try:
                # JSON publishing keeps ₹ and other non-English text intact
                msg = {"topic": self.cfg.ntfy_topic, "title": title, "message": body,
                       "priority": PRIORITY.get(kind, 3), "tags": [TAGS.get(kind, "bell")]}
                self._send(self.cfg.ntfy_server, json.dumps(msg).encode("utf-8"), {"Content-Type": "application/json"})
                ok = True
            except Exception as e:
                log.warning("ntfy failed: %s", e)
        if self.cfg.telegram_token and self.cfg.telegram_chat:
            try:
                data = json.dumps({"chat_id": self.cfg.telegram_chat, "text": f"{title}\n{body}"}).encode()
                self._send(f"https://api.telegram.org/bot{self.cfg.telegram_token}/sendMessage", data, {"Content-Type": "application/json"})
                ok = True
            except Exception as e:
                log.warning("telegram failed: %s", e)
        if not self.configured:
            log.info("ALERT (no phone set up): %s | %s", title, body)
        return ok
