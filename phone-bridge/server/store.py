"""Transactional session and command state. Device commands are delivered at most once."""
import hashlib
import json
import secrets
import sqlite3
import threading
import time
import uuid

from .protocol import required_capabilities


class BridgeError(Exception):
    def __init__(self, status, message):
        self.status = status
        super().__init__(message)


def digest(value):
    return hashlib.sha256(value.encode()).hexdigest()


class Store:
    def __init__(self, path, clock=time.time):
        self.clock = clock
        self.lock = threading.RLock()
        self.changed = threading.Condition(self.lock)
        self.db = sqlite3.connect(path, check_same_thread=False)
        self.db.row_factory = sqlite3.Row
        self.db.executescript("""
            PRAGMA journal_mode=WAL;
            CREATE TABLE IF NOT EXISTS pairing (
                code TEXT PRIMARY KEY, expires REAL NOT NULL
            );
            CREATE TABLE IF NOT EXISTS sessions (
                id TEXT PRIMARY KEY, token_hash TEXT NOT NULL UNIQUE,
                name TEXT NOT NULL, state TEXT NOT NULL, seen REAL NOT NULL,
                expires REAL NOT NULL
            );
            CREATE TABLE IF NOT EXISTS commands (
                id TEXT PRIMARY KEY, session_id TEXT NOT NULL,
                request_id TEXT NOT NULL, payload TEXT NOT NULL, state TEXT NOT NULL,
                expires REAL NOT NULL, result TEXT,
                UNIQUE(session_id, request_id)
            );
        """)
        columns = {row[1] for row in self.db.execute("PRAGMA table_info(sessions)")}
        if "client_version" not in columns:
            self.db.execute("ALTER TABLE sessions ADD COLUMN client_version TEXT NOT NULL DEFAULT '0.1.0'")
        if "capabilities" not in columns:
            self.db.execute("ALTER TABLE sessions ADD COLUMN capabilities TEXT NOT NULL DEFAULT '[]'")
        # A broker restart never resumes previously authorized control.
        with self.db:
            self.db.execute("UPDATE sessions SET state='stopped'")
            self.db.execute("UPDATE commands SET state='cancelled', result=NULL WHERE state IN ('pending','running')")

    def _expire(self):
        now = self.clock()
        self.db.execute("DELETE FROM pairing WHERE expires <= ?", (now,))
        self.db.execute("UPDATE commands SET state='expired', result=NULL WHERE expires<=? AND state IN ('pending','running')", (now,))
        self.db.execute("UPDATE sessions SET state='stopped' WHERE expires<=?", (now,))
        self.db.execute("UPDATE commands SET state='cancelled', result=NULL WHERE session_id IN (SELECT id FROM sessions WHERE state='stopped')", ())

    def pairing_code(self):
        with self.lock, self.db:
            self._expire()
            if self.db.execute("SELECT COUNT(*) FROM pairing").fetchone()[0] >= 20:
                raise BridgeError(429, "Demasiados códigos pendientes")
            code = secrets.token_hex(4).upper()
            self.db.execute("INSERT INTO pairing VALUES (?,?)", (digest(code), self.clock() + 300))
            return {"code": code, "expires_in": 300}

    def pair(self, code, name, client_version="0.1.0", capabilities=()):
        with self.lock, self.db:
            self._expire()
            row = self.db.execute("DELETE FROM pairing WHERE code=? RETURNING code", (digest(code.strip().upper()),)).fetchone()
            if not row:
                raise BridgeError(403, "Código inválido o vencido")
            token = secrets.token_urlsafe(32)
            session_id = str(uuid.uuid4())
            now = self.clock()
            self.db.execute(
                "INSERT INTO sessions(id,token_hash,name,state,seen,expires,client_version,capabilities) "
                "VALUES (?,?,?,?,?,?,?,?)",
                (session_id, digest(token), name, "paired", now, now + 3600,
                 client_version, json.dumps(sorted(set(capabilities)))))
            return {"session_id": session_id, "device_token": token, "expires_in": 3600}

    def _device(self, token):
        row = self.db.execute("SELECT * FROM sessions WHERE token_hash=?", (digest(token),)).fetchone()
        if not row or row["expires"] <= self.clock():
            raise BridgeError(401, "Sesión vencida. Vincula de nuevo.")
        return row

    def activate(self, token):
        with self.lock, self.db:
            self._expire()
            row = self._device(token)
            if row["state"] != "paired":
                raise BridgeError(409, "Esta sesión ya fue iniciada. Vincula de nuevo.")
            self.db.execute("UPDATE sessions SET state='active', seen=? WHERE id=?", (self.clock(), row["id"]))
            return {"state": "active"}

    def stop(self, token):
        with self.lock, self.db:
            row = self._device(token)
            self.db.execute("UPDATE sessions SET state='stopped' WHERE id=?", (row["id"],))
            self.db.execute("UPDATE commands SET state='cancelled', result=NULL WHERE session_id=?", (row["id"],))
            self.changed.notify_all()
            return {"state": "stopped"}

    def sessions(self):
        with self.lock, self.db:
            self._expire()
            rows = self.db.execute("SELECT id,name,state,seen,expires,client_version,capabilities FROM sessions ORDER BY seen DESC").fetchall()
            return [{**dict(row), "capabilities": json.loads(row["capabilities"])} for row in rows]

    def submit(self, session_id, request_id, payload):
        with self.lock, self.db:
            self._expire()
            prior = self.db.execute("SELECT * FROM commands WHERE session_id=? AND request_id=?", (session_id, request_id)).fetchone()
            encoded = json.dumps(payload, sort_keys=True)
            if prior:
                if prior["payload"] != encoded:
                    raise BridgeError(409, "El identificador ya corresponde a otra acción")
                return self._public(prior)
            row = self.db.execute("SELECT * FROM sessions WHERE id=?", (session_id,)).fetchone()
            if not row or row["state"] != "active" or self.clock() - row["seen"] > 10:
                raise BridgeError(409, "El teléfono no tiene una sesión activa y conectada")
            missing = required_capabilities(payload) - set(json.loads(row["capabilities"]))
            if missing:
                raise BridgeError(409, "Actualiza la APK. Faltan capacidades: " + ", ".join(sorted(missing)))
            if self.db.execute("SELECT id FROM commands WHERE session_id=? AND state IN ('pending','running')", (session_id,)).fetchone():
                raise BridgeError(409, "Espera el resultado de la acción anterior")
            command_id = str(uuid.uuid4())
            duration = payload["action"].get("timeout_ms", 0) / 1000 if payload["action"]["type"] == "batch" else 0
            self.db.execute("INSERT INTO commands VALUES (?,?,?,?,?,?,NULL)",
                            (command_id, session_id, request_id, encoded, "pending", self.clock() + 20 + duration))
            self.changed.notify_all()
            return self.get_command(command_id)

    @staticmethod
    def _public(row):
        return {"id": row["id"], "session_id": row["session_id"], "state": row["state"],
                "expires_at": row["expires"], "result": json.loads(row["result"]) if row["result"] else None}

    def get_command(self, command_id):
        with self.lock, self.db:
            self._expire()
            row = self.db.execute("SELECT * FROM commands WHERE id=?", (command_id,)).fetchone()
            if not row:
                raise BridgeError(404, "Acción desconocida")
            return self._public(row)

    def next_command(self, token):
        with self.lock, self.db:
            self._expire()
            session = self._device(token)
            if session["state"] != "active":
                raise BridgeError(409, "Sesión detenida")
            self.db.execute("UPDATE sessions SET seen=? WHERE id=?", (self.clock(), session["id"]))
            row = self.db.execute("SELECT * FROM commands WHERE session_id=? AND state='pending' ORDER BY rowid LIMIT 1", (session["id"],)).fetchone()
            if not row:
                return {"command": None, "server_time": self.clock()}
            self.db.execute("UPDATE commands SET state='running' WHERE id=?", (row["id"],))
            return {"server_time": self.clock(), "command": {"id": row["id"], "expires_at": row["expires"], **json.loads(row["payload"])}}

    def wait_next(self, token, wait_ms=0):
        """Wait under a condition, releasing the lock while idle."""
        started = time.monotonic()
        deadline = started + wait_ms / 1000
        with self.changed:
            while True:
                response = self.next_command(token)
                remaining = deadline - time.monotonic()
                if response["command"] is not None or remaining <= 0:
                    response["waited_ms"] = int((time.monotonic() - started) * 1000)
                    return response
                self.changed.wait(min(remaining, 1.0))

    def wait_result(self, command_id, wait_ms=0):
        deadline = time.monotonic() + wait_ms / 1000
        with self.changed:
            while True:
                response = self.get_command(command_id)
                remaining = deadline - time.monotonic()
                if response["state"] not in ("pending", "running") or remaining <= 0:
                    return response
                self.changed.wait(min(remaining, 1.0))

    def complete(self, token, command_id, result):
        with self.lock, self.db:
            self._expire()
            session = self._device(token)
            row = self.db.execute("SELECT * FROM commands WHERE id=? AND session_id=?", (command_id, session["id"])).fetchone()
            if not row:
                raise BridgeError(404, "Acción desconocida")
            encoded = json.dumps(result, sort_keys=True)
            if row["state"] == "done" and row["result"] == encoded:
                return {"state": "done"}
            if session["state"] != "active" or row["state"] != "running":
                raise BridgeError(409, "Acción vencida, detenida o ya resuelta")
            self.db.execute("UPDATE commands SET state='done', result=? WHERE id=?", (encoded, command_id))
            self.db.execute("UPDATE sessions SET seen=? WHERE id=?", (self.clock(), session["id"]))
            self.changed.notify_all()
            return {"state": "done"}
