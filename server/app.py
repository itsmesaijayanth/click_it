import hashlib
import hmac
import os
import secrets
import sqlite3
import time
from contextlib import contextmanager
from pathlib import Path

from fastapi import FastAPI, HTTPException, Request, Depends
from fastapi.responses import HTMLResponse
from pydantic import BaseModel, Field

DB = os.environ.get("FASTACCEPT_DB", str(Path(__file__).with_name("data.sqlite3")))
app = FastAPI(title="FastAccept")
SESSION_SECONDS = 86400

@contextmanager
def database():
    db = sqlite3.connect(DB, timeout=10)
    db.row_factory = sqlite3.Row
    db.execute("PRAGMA foreign_keys=ON")
    try:
        yield db
        db.commit()
    except Exception:
        db.rollback()
        raise
    finally:
        db.close()

def password_hash(password, salt=None):
    salt = salt or secrets.token_hex(16)
    digest = hashlib.scrypt(password.encode(), salt=salt.encode(), n=16384, r=8, p=1).hex()
    return salt + ":" + digest

def matches(password, stored):
    return hmac.compare_digest(password_hash(password, stored.split(":")[0]), stored)

def token_hash(token):
    return hashlib.sha256(token.encode()).hexdigest()

def init():
    with database() as db:
        db.executescript("""
        CREATE TABLE IF NOT EXISTS users(id INTEGER PRIMARY KEY, email TEXT UNIQUE NOT NULL,
          password TEXT NOT NULL, admin INTEGER NOT NULL DEFAULT 0, suspended INTEGER NOT NULL DEFAULT 0,
          access_until INTEGER NOT NULL DEFAULT 0);
        CREATE TABLE IF NOT EXISTS sessions(token TEXT PRIMARY KEY, user_id INTEGER NOT NULL REFERENCES users(id),
          expires INTEGER NOT NULL);
        CREATE TABLE IF NOT EXISTS ride_activity(id TEXT PRIMARY KEY, user_id INTEGER NOT NULL REFERENCES users(id),
          recorded INTEGER NOT NULL, status TEXT NOT NULL, base_paise INTEGER NOT NULL,
          bonus_paise INTEGER NOT NULL, pickup_km REAL NOT NULL, trip_km REAL NOT NULL, latency_us INTEGER);
        CREATE INDEX IF NOT EXISTS ride_activity_user ON ride_activity(user_id, recorded);
        """)
        email, password = os.getenv("ADMIN_EMAIL"), os.getenv("ADMIN_PASSWORD")
        if email and password and len(password) >= 12:
            db.execute("INSERT OR IGNORE INTO users(email,password,admin) VALUES(?,?,1)",
                       (email.strip().lower(), password_hash(password)))

init()

class Credentials(BaseModel):
    email: str = Field(min_length=3, max_length=254)
    password: str = Field(min_length=12, max_length=128)

def email_value(value):
    value = value.strip().lower()
    if "@" not in value or "." not in value.split("@")[-1] or any(c.isspace() for c in value):
        raise HTTPException(400, "Invalid email")
    return value

def session(db, uid):
    token = secrets.token_urlsafe(32)
    db.execute("INSERT INTO sessions VALUES(?,?,?)", (token_hash(token), uid, int(time.time()) + SESSION_SECONDS))
    return {"token": token}

def current(request: Request):
    auth = request.headers.get("authorization", "")
    if not auth.startswith("Bearer "):
        raise HTTPException(401, "Login required")
    with database() as db:
        user = db.execute("SELECT users.* FROM sessions JOIN users ON users.id=sessions.user_id "
                          "WHERE token=? AND expires>?", (token_hash(auth[7:]), int(time.time()))).fetchone()
    if not user or user["suspended"]:
        raise HTTPException(401, "Account unavailable")
    return dict(user)

def admin(user=Depends(current)):
    if not user["admin"]:
        raise HTTPException(403, "Admin required")
    return user

def public(user):
    return {k: user[k] for k in ("id", "email", "admin", "suspended", "access_until")} | {
        "active": not user["suspended"] and user["access_until"] > int(time.time())}

@app.post("/register")
def register(body: Credentials):
    email = email_value(body.email)
    try:
        with database() as db:
            uid = db.execute("INSERT INTO users(email,password) VALUES(?,?)", (email, password_hash(body.password))).lastrowid
            return session(db, uid)
    except sqlite3.IntegrityError:
        raise HTTPException(409, "Email already registered")

@app.post("/login")
def login(body: Credentials):
    with database() as db:
        user = db.execute("SELECT * FROM users WHERE email=?", (email_value(body.email),)).fetchone()
        if not user or not matches(body.password, user["password"]) or user["suspended"]:
            raise HTTPException(401, "Invalid credentials")
        return session(db, user["id"])

@app.post("/logout")
def logout(request: Request, user=Depends(current)):
    with database() as db:
        db.execute("DELETE FROM sessions WHERE token=?", (token_hash(request.headers["authorization"][7:]),))
    return {"ok": True}

@app.get("/me")
def me(user=Depends(current)):
    return public(user)

class Manage(BaseModel):
    suspended: bool | None = None
    access_until: int | None = Field(default=None, ge=0)

@app.get("/admin/users")
def users(_=Depends(admin)):
    with database() as db:
        return [public(row) for row in db.execute("SELECT * FROM users ORDER BY id DESC")]

@app.patch("/admin/users/{uid}")
def manage(uid: int, body: Manage, actor=Depends(admin)):
    if uid == actor["id"] and body.suspended:
        raise HTTPException(400, "Cannot suspend yourself")
    with database() as db:
        if not db.execute("SELECT 1 FROM users WHERE id=?", (uid,)).fetchone():
            raise HTTPException(404, "User not found")
        for field in ("suspended", "access_until"):
            value = getattr(body, field)
            if value is not None:
                db.execute(f"UPDATE users SET {field}=? WHERE id=?", (value, uid))
        if body.suspended:
            db.execute("DELETE FROM sessions WHERE user_id=?", (uid,))
    return {"ok": True}

class RideActivity(BaseModel):
    id: str = Field(min_length=36, max_length=36)
    status: str
    base_paise: int = Field(ge=0, le=100000000)
    bonus_paise: int = Field(ge=0, le=100000000)
    pickup_km: float = Field(ge=0, le=10000, allow_inf_nan=False)
    trip_km: float = Field(ge=0, le=10000, allow_inf_nan=False)
    latency_us: int | None = Field(default=None, ge=0, le=600000000)

@app.post("/activity")
def record_activity(body: RideActivity, user=Depends(current)):
    if body.status not in ("dispatched", "dispatch_failed"):
        raise HTTPException(400, "Invalid activity status")
    with database() as db:
        existing = db.execute("SELECT user_id FROM ride_activity WHERE id=?", (body.id,)).fetchone()
        if existing and existing["user_id"] != user["id"]:
            raise HTTPException(409, "Activity ID already used")
        db.execute("INSERT OR IGNORE INTO ride_activity VALUES(?,?,?,?,?,?,?,?,?)",
                   (body.id, user["id"], int(time.time()), body.status, body.base_paise,
                    body.bonus_paise, body.pickup_km, body.trip_km, body.latency_us))
    return {"ok": True}

@app.get("/activity")
def own_activity(user=Depends(current)):
    with database() as db:
        return [dict(row) for row in db.execute(
            "SELECT * FROM ride_activity WHERE user_id=? ORDER BY recorded DESC LIMIT 200", (user["id"],))]

@app.get("/admin/activity")
def all_activity(user=Depends(admin)):
    with database() as db:
        return [dict(row) for row in db.execute(
            "SELECT ride_activity.*, users.email FROM ride_activity JOIN users ON users.id=ride_activity.user_id "
            "ORDER BY recorded DESC LIMIT 500")]

@app.get("/health")
def health():
    with database() as db:
        db.execute("SELECT 1 FROM users LIMIT 1").fetchone()
    return {"status": "ok"}

@app.get("/", response_class=HTMLResponse)
def dashboard():
    return Path(__file__).with_name("dashboard.html").read_text()
