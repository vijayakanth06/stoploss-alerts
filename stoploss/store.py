"""SQLite storage. Records are JSON so the schema stays simple."""
from __future__ import annotations
import json
import sqlite3
import threading
import time
from pathlib import Path
from typing import List, Optional

SCHEMA = """
create table if not exists positions(id integer primary key, data text not null, created real not null);
create table if not exists ipos(id integer primary key, data text not null);
create table if not exists events(id integer primary key, ts real, pid integer, kind text, title text, body text);
create table if not exists history(pid integer, ts real, price real, stop real);
create index if not exists history_pid on history(pid, ts);
create table if not exists kv(k text primary key, v text);
"""


class Store:
    def __init__(self, path: Path):
        self.db = sqlite3.connect(str(path), check_same_thread=False)
        self.db.executescript(SCHEMA)
        self.lock = threading.RLock()

    # positions
    def positions(self) -> List[dict]:
        with self.lock:
            return [dict(json.loads(d), id=i) for i, d in self.db.execute("select id, data from positions order by id")]

    def position(self, pid: int) -> Optional[dict]:
        with self.lock:
            r = self.db.execute("select data from positions where id=?", (pid,)).fetchone()
            return dict(json.loads(r[0]), id=pid) if r else None

    def save_position(self, rec: dict) -> int:
        rec = dict(rec)
        pid = rec.pop("id", None)
        with self.lock, self.db:
            if pid:
                self.db.execute("update positions set data=? where id=?", (json.dumps(rec), pid))
                return pid
            return self.db.execute("insert into positions(data, created) values(?,?)", (json.dumps(rec), time.time())).lastrowid

    def delete_position(self, pid: int, keep_history: bool = False):
        with self.lock, self.db:
            self.db.execute("delete from positions where id=?", (pid,))
            if not keep_history:
                self.db.execute("delete from history where pid=?", (pid,))

    def restore_position(self, rec: dict):
        rec = dict(rec)
        pid = rec.pop("id")
        with self.lock, self.db:
            self.db.execute("insert into positions(id, data, created) values(?,?,?)", (pid, json.dumps(rec), time.time()))

    def purge_orphan_history(self, keep=()):
        with self.lock, self.db:
            q = "delete from history where pid not in (select id from positions)"
            if keep:
                q += " and pid not in (%s)" % ",".join("?" * len(keep))
            self.db.execute(q, tuple(keep))

    # ipos
    def ipos(self) -> List[dict]:
        with self.lock:
            return [dict(json.loads(d), id=i) for i, d in self.db.execute("select id, data from ipos order by id")]

    def save_ipo(self, rec: dict) -> int:
        rec = dict(rec)
        iid = rec.pop("id", None)
        with self.lock, self.db:
            if iid:
                self.db.execute("update ipos set data=? where id=?", (json.dumps(rec), iid))
                return iid
            return self.db.execute("insert into ipos(data) values(?)", (json.dumps(rec),)).lastrowid

    def delete_ipo(self, iid: int):
        with self.lock, self.db:
            self.db.execute("delete from ipos where id=?", (iid,))

    # events and history
    def add_event(self, pid, kind, title, body, ts=None):
        with self.lock, self.db:
            self.db.execute("insert into events(ts,pid,kind,title,body) values(?,?,?,?,?)", (ts or time.time(), pid, kind, title, body))

    def events(self, limit=30) -> List[dict]:
        with self.lock:
            rows = self.db.execute("select id, ts, pid, kind, title, body from events order by id desc limit ?", (limit,)).fetchall()
        return [dict(zip(("id", "ts", "pid", "kind", "title", "body"), r)) for r in rows]

    def add_history(self, pid, ts, price, stop):
        with self.lock, self.db:
            self.db.execute("insert into history values(?,?,?,?)", (pid, ts, price, stop))
            # keep about two weeks of 20-second checks per position
            self.db.execute("delete from history where pid=? and ts < ?", (pid, ts - 14 * 86400))

    def history(self, pid, limit=400) -> List[tuple]:
        with self.lock:
            rows = self.db.execute("select ts, price, stop from history where pid=? order by ts desc limit ?", (pid, limit)).fetchall()
        return rows[::-1]

    def kv_get(self, k, default=None):
        with self.lock:
            r = self.db.execute("select v from kv where k=?", (k,)).fetchone()
            return r[0] if r else default

    def kv_set(self, k, v):
        with self.lock, self.db:
            self.db.execute("insert or replace into kv values(?,?)", (k, str(v)))
