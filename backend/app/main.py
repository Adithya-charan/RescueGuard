"""RESCUEGRID AI API. The server is one more store-and-forward node: it holds signed envelopes,
cannot read encrypted ones, and answers with an authority-signed receipt."""
from __future__ import annotations

import base64
import hashlib
import hmac
import json
import logging
import math
import time
from collections import defaultdict, deque
from datetime import datetime, timezone
from functools import lru_cache

from fastapi import Depends, FastAPI, HTTPException, Query, Request, Response
from pydantic import BaseModel, Field
from sqlalchemy import text
from sqlalchemy.exc import SQLAlchemyError

from . import hazards, protocol, providers
from .config import get_settings
from .db import transaction

log = logging.getLogger("rescuegrid")
app = FastAPI(title="RESCUEGRID AI API", version="0.2.0",
              description="Experimental decision-support prototype. Not an emergency dispatch service.",
              # The server may be reachable from the whole internet, so the interactive API pages are off.
              docs_url=None, redoc_url=None, openapi_url=None)

MAX_BATCH = 50
CLOCK_WINDOW = 300


@lru_cache
def authority():
    encoded = get_settings().authority_private_key
    if not encoded:
        raise HTTPException(503, "Authority key not configured. Run: python -m app.keys")
    return protocol.load_private(base64.b64decode(encoded))


def authority_public() -> bytes:
    return protocol.public_der(authority())


# ------------------------------------------------------------------ limits and request authentication

_hits: dict[str, deque] = defaultdict(deque)


def limit(bucket: str, per_minute: int):
    def dependency(request: Request) -> None:
        key = f"{bucket}:{request.client.host if request.client else '?'}"
        window = _hits[key]
        now = time.monotonic()
        while window and now - window[0] > 60:
            window.popleft()
        if len(window) >= per_minute:
            raise HTTPException(429, "Too many requests; try again shortly")
        window.append(now)

    return dependency


class Caller(BaseModel):
    key_id: str
    role: int = 0


async def signed_request(request: Request) -> Caller:
    """Proof of possession of a device key; a valid authority certificate adds a role.

    Signature covers: METHOD \\n path?query \\n timestamp \\n sha256(body) hex.
    """
    headers = request.headers
    try:
        public = base64.b64decode(headers["x-device-key"], validate=True)
        signature = base64.b64decode(headers["x-signature"], validate=True)
        timestamp = int(headers["x-timestamp"])
    except (KeyError, ValueError):
        raise HTTPException(401, "Signed request headers are required") from None
    if abs(time.time() - timestamp) > CLOCK_WINDOW:
        raise HTTPException(401, "Request timestamp is outside the accepted window; check the device clock")
    target = request.url.path + (f"?{request.url.query}" if request.url.query else "")
    body = await request.body()
    message = f"{request.method}\n{target}\n{timestamp}\n{hashlib.sha256(body).hexdigest()}".encode()
    if not protocol.verify(public, message, signature):
        raise HTTPException(401, "Bad request signature")

    caller = Caller(key_id=protocol.key_id(public).hex())
    if encoded := headers.get("x-device-cert"):
        try:
            cert = protocol.Cert.decode(base64.b64decode(encoded, validate=True))
        except ValueError:
            raise HTTPException(401, "Unreadable certificate") from None
        if cert.sign_pub == public and cert.is_valid(authority_public(), int(time.time())):
            with transaction() as conn:
                revoked = conn.execute(
                    text("SELECT revoked_at IS NOT NULL FROM devices WHERE key_id = :k"), {"k": caller.key_id}
                ).scalar()
            if revoked:
                raise HTTPException(403, "This credential has been revoked")
            caller.role = int(cert.role)
    return caller


def audit(conn, actor: str, action: str, detail: dict) -> None:
    conn.execute(
        text("INSERT INTO audit_log (actor, action, detail) VALUES (:a, :b, CAST(:d AS jsonb))"),
        {"a": actor, "b": action, "d": json.dumps(detail)},
    )


@app.exception_handler(SQLAlchemyError)
async def database_error(_: Request, exc: SQLAlchemyError):
    from fastapi.responses import JSONResponse

    log.error("database error: %s", type(exc).__name__)  # no statement text or parameters in logs
    return JSONResponse({"detail": "Database unavailable"}, status_code=503)


# ------------------------------------------------------------------ health, enrollment

@app.get("/v1/health")
def health() -> dict:
    settings = get_settings()
    try:
        with transaction() as conn:
            postgis = conn.execute(text("SELECT extversion FROM pg_extension WHERE extname='postgis'")).scalar()
            conn.execute(text("SELECT 1 FROM messages LIMIT 1"))
        database = "OK"
    except SQLAlchemyError:
        database, postgis = "UNAVAILABLE", None
    return {
        "status": "ok" if database == "OK" else "degraded",
        "database": database,
        "postgis": postgis,
        "configured": {
            "authorityKey": bool(settings.authority_private_key),
            "openweather": bool(settings.openweather_api_key),
            "windy": bool(settings.windy_api_key),
        },
        "time": int(time.time()),
    }


class EnrollIn(BaseModel):
    role: str = Field(pattern="^(RESCUER|OFFICER)$")
    name: str = Field(min_length=2, max_length=40)
    signPub: str = Field(max_length=400)
    encPub: str = Field(max_length=400)
    code: str = Field(max_length=40)


def _typed(code: str) -> bytes:
    """An access code as typed on a phone: case, spaces and dashes do not matter."""
    return "".join(c for c in code.upper() if c.isascii() and c.isalnum()).encode()


@app.post("/v1/enroll", dependencies=[Depends(limit("enroll", 6))])
def enroll(body: EnrollIn, caller: Caller = Depends(signed_request)) -> dict:
    settings = get_settings()
    role = protocol.Role[body.role]
    expected = settings.officer_enroll_code if role == protocol.Role.OFFICER else settings.rescuer_enroll_code
    if not expected or not hmac.compare_digest(_typed(body.code), _typed(expected)):
        with transaction() as conn:
            audit(conn, caller.key_id, "ENROLL_REFUSED", {"role": body.role})
        raise HTTPException(403, "Enrollment code not accepted")
    try:
        sign_pub = base64.b64decode(body.signPub, validate=True)
        enc_pub = base64.b64decode(body.encPub, validate=True)
        protocol.load_public(sign_pub)
        protocol.load_public(enc_pub)
    except ValueError:
        raise HTTPException(422, "Public keys must be base64 P-256 keys") from None
    key_id = protocol.key_id(sign_pub).hex()
    if key_id != caller.key_id:
        raise HTTPException(403, "The request must be signed by the key being enrolled")

    now = int(time.time())
    expires = now + settings.cert_days * 86400
    cert = protocol.Cert.issue(authority(), role, body.name.strip(), "*", sign_pub, enc_pub, now - 300, expires)
    with transaction() as conn:
        conn.execute(
            text(
                """INSERT INTO devices (key_id, sign_pub, enc_pub, role, name, incident_id, cert, expires_at)
                   VALUES (:k, :s, :e, :r, :n, '*', :c, to_timestamp(:x))
                   ON CONFLICT (key_id) DO UPDATE SET role = :r, name = :n, enc_pub = :e, cert = :c,
                       expires_at = to_timestamp(:x)
                   WHERE devices.revoked_at IS NULL"""
            ),
            {"k": key_id, "s": sign_pub, "e": enc_pub, "r": int(role), "n": cert.name, "c": cert.encoded,
             "x": expires},
        )
        audit(conn, key_id, "ENROLLED", {"role": body.role, "name": cert.name})
    return {"cert": base64.b64encode(cert.encoded).decode(), "role": body.role, "expiresAt": expires}


@app.get("/v1/responders", dependencies=[Depends(limit("responders", 30))])
def responders() -> dict:
    """Certificates of current responders, so phones can encrypt an SOS to them while offline later."""
    with transaction() as conn:
        rows = conn.execute(
            text("SELECT cert FROM devices WHERE revoked_at IS NULL AND expires_at > now() "
                 "ORDER BY role DESC, created_at DESC LIMIT 16")
        ).all()
    return {"certs": [base64.b64encode(bytes(r.cert)).decode() for r in rows]}


# ------------------------------------------------------------------ sync

class PushIn(BaseModel):
    envelopes: list[str] = Field(max_length=MAX_BATCH)


def _location(env: protocol.Envelope) -> tuple[float, float] | None:
    payload = env.json_payload()  # None for encrypted messages: the server never sees their position
    if not payload:
        return None
    lat, lon = payload.get("lat"), payload.get("lon")
    if not all(isinstance(v, (int, float)) and math.isfinite(v) for v in (lat, lon)):
        return None
    return (float(lat), float(lon)) if -90 <= lat <= 90 and -180 <= lon <= 180 else None


def _store(env: protocol.Envelope, role: protocol.Role, uploader: str, now: int) -> dict:
    receipt = protocol.cloud_receipt(authority(), env, now).encode() if env.type != protocol.MsgType.RECEIPT else None
    point = _location(env)
    with transaction() as conn:
        conn.execute(text("SELECT pg_advisory_xact_lock(4801)"))  # keeps cursor order equal to commit order
        inserted = conn.execute(
            text(
                """INSERT INTO messages (incident_id, msg_id, body_id, type, sender_key_id, sender_role,
                       recipient_key_id, encrypted, envelope, receipt, created_at, expires_at, uploader_key_id,
                       location)
                   VALUES (:incident, :msg, :body, :type, :sender, :role, :recipient, :encrypted, :envelope,
                       :receipt, to_timestamp(:created), to_timestamp(:expires), :uploader,
                       CASE WHEN CAST(:lon AS float8) IS NULL THEN NULL
                            ELSE ST_SetSRID(ST_MakePoint(:lon, :lat), 4326)::geography END)
                   ON CONFLICT (incident_id, msg_id) DO NOTHING
                   RETURNING seq"""
            ),
            {
                "incident": env.incident_id, "msg": env.msg_id, "body": env.id, "type": int(env.type),
                "sender": env.sender_key_id, "role": int(role), "recipient": env.recipient.hex(),
                "encrypted": env.encrypted, "envelope": env.encode(), "receipt": receipt,
                "created": env.created_at, "expires": env.expires_at, "uploader": uploader,
                "lat": point[0] if point else None, "lon": point[1] if point else None,
            },
        ).scalar()
        if inserted is None:
            row = conn.execute(
                text("SELECT body_id, receipt FROM messages WHERE incident_id = :i AND msg_id = :m"),
                {"i": env.incident_id, "m": env.msg_id},
            ).one()
            if row.body_id != env.id:
                audit(conn, uploader, "MESSAGE_CONFLICT", {"existing": row.body_id, "offered": env.id})
                return {"id": env.id, "status": "CONFLICT", "reason": "message id reused with different content"}
            status, receipt = "DUPLICATE", bytes(row.receipt) if row.receipt else None
        else:
            status = "STORED"
    return {"id": env.id, "status": status, "receipt": base64.b64encode(receipt).decode() if receipt else None}


@app.post("/v1/sync/push", dependencies=[Depends(limit("push", 60))])
def push(body: PushIn, caller: Caller = Depends(signed_request)) -> dict:
    results = []
    now = int(time.time())
    for item in body.envelopes:
        try:
            env = protocol.Envelope.decode(base64.b64decode(item, validate=True))
        except ValueError as exc:
            results.append({"id": None, "status": "REJECTED", "reason": str(exc)})
            continue
        verdict = protocol.check(env, authority_public(), now)
        if not verdict.ok:
            results.append({"id": env.id, "status": "REJECTED", "reason": verdict.reason})
            continue
        results.append(_store(env, verdict.role, caller.key_id, now))
    return {"results": results}


@app.get("/v1/sync/pull", dependencies=[Depends(limit("pull", 60))])
def pull(cursor: int = Query(0, ge=0), limit_: int = Query(100, alias="limit", ge=1, le=200),
         caller: Caller = Depends(signed_request)) -> dict:
    """Public alerts and status for everyone; SOS and reports only for responders or their author."""
    responder = caller.role > 0
    with transaction() as conn:
        rows = conn.execute(
            text(
                """SELECT seq, envelope, receipt, sender_key_id, recipient_key_id, type FROM messages
                   WHERE seq > :cursor AND expires_at > now() AND (
                         type IN (2, 4, 6)                                    -- alert, status, beacon
                      OR (type = 7 AND (recipient_key_id = :broadcast OR recipient_key_id = :me OR sender_key_id = :me))
                      OR (type = 3 AND recipient_key_id = :me)               -- receipts addressed to the caller
                      OR (type IN (1, 5) AND (:responder OR sender_key_id = :me))
                   )
                   ORDER BY seq LIMIT :limit"""
            ),
            {"cursor": cursor, "me": caller.key_id, "broadcast": protocol.BROADCAST.hex(),
             "responder": responder, "limit": limit_},
        ).all()
        # Lets a phone notice that the numbering started again (a reset or restored database).
        latest = conn.execute(text("SELECT COALESCE(MAX(seq), 0) FROM messages")).scalar_one()
    envelopes = []
    for row in rows:
        envelopes.append(base64.b64encode(bytes(row.envelope)).decode())
        # The author learns the cloud has it even if the original upload came through someone else's phone.
        if row.sender_key_id == caller.key_id and row.receipt:
            envelopes.append(base64.b64encode(bytes(row.receipt)).decode())
    return {"envelopes": envelopes, "cursor": rows[-1].seq if rows else cursor, "more": len(rows) == limit_,
            "latest": latest, "serverTime": datetime.now(timezone.utc).isoformat(timespec="seconds")}


# ------------------------------------------------------------------ global public data

def _source(call):
    try:
        return call()
    except providers.SourceError as exc:
        raise HTTPException(502, {"source": exc.code}) from None


@app.get("/v1/weather", dependencies=[Depends(limit("weather", 60))])
def get_weather(lat: float = Query(ge=-90, le=90), lon: float = Query(ge=-180, le=180)) -> dict:
    return providers.weather(lat, lon)


@app.get("/v1/geocode", dependencies=[Depends(limit("geocode", 30))])
def get_geocode(q: str = Query(min_length=2, max_length=80)) -> dict:
    return {"results": _source(lambda: providers.geocode(q.strip())), "source": "OpenWeather"}


@app.get("/v1/disasters", dependencies=[Depends(limit("disasters", 30))])
def get_disasters() -> dict:
    return providers.disasters()


@app.get("/v1/disasters/geometry", dependencies=[Depends(limit("outline", 60))])
def get_outline(event: str = Query(max_length=40), episode: int = Query(ge=0, le=10**9)) -> dict:
    return _source(lambda: hazards.gdacs_outline(event, episode))


@app.get("/v1/warnings", dependencies=[Depends(limit("warnings", 30))])
def get_warnings() -> dict:
    return hazards.warnings()


@app.get("/v1/warnings/geometry", dependencies=[Depends(limit("warning-outline", 60))])
def get_warning_outline(id: int = Query(ge=1, le=10**18)) -> dict:
    return _source(lambda: hazards.warning_outline(id))


@app.get("/v1/tiles/{layer}/{z}/{x}/{y}.png", dependencies=[Depends(limit("tiles", 600))])
def get_tile(layer: str, z: int, x: int, y: int) -> Response:
    return Response(_source(lambda: hazards.weather_tile(layer, z, x, y)), media_type="image/png",
                    headers={"Cache-Control": "public, max-age=600"})


@app.get("/v1/river", dependencies=[Depends(limit("river", 30))])
def get_river(lat: float = Query(ge=-90, le=90), lon: float = Query(ge=-180, le=180)) -> dict:
    return _source(lambda: providers.river(lat, lon))


@app.get("/v1/places", dependencies=[Depends(limit("places", 12))])
def get_places(lat: float = Query(ge=-90, le=90), lon: float = Query(ge=-180, le=180),
               radius: int = Query(3000, ge=200, le=10000)) -> dict:
    return _source(lambda: providers.places(lat, lon, radius))
