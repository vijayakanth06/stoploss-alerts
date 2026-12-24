"""Run with:  python -m stoploss"""
import logging
import signal
import threading

from .config import Config, ROOT
from .market import load_holidays
from .notify import Notifier
from .rotation import Rotator
from .server import serve
from .service import Service
from .sources import ALL
from .sources.yahoo import Yahoo, daily_candles
from .store import Store


def main():
    logging.basicConfig(level=logging.INFO, format="%(asctime)s %(message)s", datefmt="%H:%M:%S")
    cfg = Config.load()
    sources = [ALL[n]() for n in cfg.sources if n in ALL]
    if not sources:
        raise SystemExit("SOURCES must name at least one of: yahoo, nse, google")
    yahoo = Yahoo()
    svc = Service(cfg, Store(cfg.data_dir / "stoploss.db"), Rotator(sources), Notifier(cfg),
                  daily_fetch=lambda s, e: daily_candles(yahoo, s, e), holidays=load_holidays(ROOT / "holidays.txt"))
    httpd = serve(svc, cfg.host, cfg.port, cfg.token)
    stop = threading.Event()
    signal.signal(signal.SIGTERM, lambda *_: stop.set())
    print(f"\nStop-loss alerts is running.\n  Open:  http://<this-server-ip>:{cfg.port}/\n  Token: {cfg.token}\n"
          f"  Phone alerts: {'ntfy topic ' + cfg.ntfy_topic if cfg.ntfy_topic else 'not set up yet (set NTFY_TOPIC in .env)'}\n"
          f"  Sources: {', '.join(s.name for s in sources)}, one every {cfg.tick_seconds} s during 9:15-15:30 IST\n")
    try:
        svc.run_forever(stop)
    except KeyboardInterrupt:
        pass
    httpd.shutdown()


if __name__ == "__main__":
    main()
