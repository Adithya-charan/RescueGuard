"""Integration tests against the real Neon database (throwaway schema rg_test, dropped afterwards)."""
import base64
import hashlib
import json
import time

import pytest
from alembic import command
from alembic.config import Config
from cryptography.hazmat.primitives.asymmetric import ec
from fastapi.testclient import TestClient
from sqlalchemy import text

from app import db, protocol
from app.config import get_settings
from app.main import _hits, app, authority_public

from .conftest import ROOT


def e(data: bytes) -> str:
    return base64.b64encode(data).decode()


class Device:
    def __init__(self, client: TestClient):
        self.client = client
        self.sign = ec.generate_private_key(ec.SECP256R1())
        self.enc = ec.generate_private_key(ec.SECP256R1())
        self.cert: protocol.Cert | None = None

    def headers(self, method: str, target: str, body: bytes) -> dict:
        ts = int(time.time())
        message = f"{method}\n{target}\n{ts}\n{hashlib.sha256(body).hexdigest()}".encode()
        headers = {"X-Device-Key": e(protocol.public_der(self.sign)), "X-Timestamp": str(ts),
                   "X-Signature": e(protocol.sign(self.sign, message)), "Content-Type": "application/json"}
        if self.cert:
            headers["X-Device-Cert"] = e(self.cert.encoded)
        return headers

    def post(self, target: str, payload: dict):
        body = json.dumps(payload).encode()
        return self.client.post(target, content=body, headers=self.headers("POST", target, body))

    def pull(self, cursor: int = 0):
        target = f"/v1/sync/pull?cursor={cursor}&limit=200"
        return self.client.get(target, headers=self.headers("GET", target, b""))

    def enroll(self, role: str, code: str):
        response = self.post("/v1/enroll", {"role": role, "name": f"Test {role}", "code": code,
                                            "signPub": e(protocol.public_der(self.sign)),
                                            "encPub": e(protocol.public_der(self.enc))})
        if response.status_code == 200:
            self.cert = protocol.Cert.decode(base64.b64decode(response.json()["cert"]))
        return response

    def message(self, kind: protocol.MsgType, payload: dict, **kw) -> protocol.Envelope:
        return protocol.Envelope.create(kind, json.dumps(payload).encode(), self.sign, int(time.time()),
                                        cert=self.cert, **kw)


def drop_schema():
    with db.engine().begin() as conn:
        conn.execute(text("DROP SCHEMA IF EXISTS rg_test CASCADE"))


@pytest.fixture(scope="module")
def client():
    assert get_settings().db_schema == "rg_test", "refusing to run against a non-test schema"
    drop_schema()
    cfg = Config(str(ROOT / "alembic.ini"))
    cfg.set_main_option("script_location", str(ROOT / "migrations"))
    command.upgrade(cfg, "head")
    yield TestClient(app)
    drop_schema()


@pytest.fixture(autouse=True)
def no_rate_limit_carryover():
    _hits.clear()


def push(device: Device, *envelopes: protocol.Envelope):
    response = device.post("/v1/sync/push", {"envelopes": [e(env.encode()) for env in envelopes]})
    assert response.status_code == 200, response.text
    return response.json()["results"]


def pulled(device: Device) -> list[protocol.Envelope]:
    response = device.pull()
    assert response.status_code == 200, response.text
    return [protocol.Envelope.decode(base64.b64decode(x)) for x in response.json()["envelopes"]]


def test_health_reports_database_and_postgis(client):
    body = client.get("/v1/health").json()
    assert body["database"] == "OK" and body["postgis"]


def test_push_is_idempotent_and_receipt_is_signed_by_the_authority(client):
    citizen = Device(client)
    sos = citizen.message(protocol.MsgType.SOS, {"category": "MEDICAL", "lat": 16.5, "lon": 80.6})
    first, = push(citizen, sos)
    again, = push(citizen, sos)
    assert (first["status"], again["status"]) == ("STORED", "DUPLICATE")
    assert first["receipt"] == again["receipt"]
    receipt = protocol.Envelope.decode(base64.b64decode(first["receipt"]))
    assert receipt.sender_pub == authority_public() and receipt.signature
    assert receipt.json_payload() == {"ref": sos.id, "kind": "CLOUD"}
    assert protocol.check(receipt, authority_public(), int(time.time())).ok
    with db.transaction() as conn:
        lat = conn.execute(text("SELECT ST_Y(location::geometry) FROM messages WHERE body_id = :i"), {"i": sos.id}).scalar()
    assert abs(lat - 16.5) < 1e-6


def test_reusing_a_message_id_with_other_content_is_a_conflict(client):
    citizen = Device(client)
    one = citizen.message(protocol.MsgType.TEXT, {"text": "one"})
    two = citizen.message(protocol.MsgType.TEXT, {"text": "two"}, msg_id=one.msg_id)
    push(citizen, one)
    assert push(citizen, two)[0]["status"] == "CONFLICT"


def test_unsigned_and_tampered_requests_are_refused(client):
    assert client.get("/v1/sync/pull?cursor=0").status_code == 401
    citizen = Device(client)
    headers = citizen.headers("GET", "/v1/sync/pull?cursor=0", b"")
    assert client.get("/v1/sync/pull?cursor=5", headers=headers).status_code == 401


def test_officer_enrollment_and_alert_permissions(client):
    citizen, officer = Device(client), Device(client)
    alert = {"alertId": "a1", "revision": 1, "title": "Move to high ground", "body": "River rising"}
    assert push(citizen, citizen.message(protocol.MsgType.ALERT, alert))[0]["status"] == "REJECTED"
    assert officer.enroll("OFFICER", "WRONG-CODE").status_code == 403
    assert officer.enroll("OFFICER", "TEST-OFFI-CODE").status_code == 200
    sent = officer.message(protocol.MsgType.ALERT, alert)
    assert push(officer, sent)[0]["status"] == "STORED"
    assert sent.id in {env.id for env in pulled(citizen)}
    assert client.get("/v1/responders").json()["certs"]


def test_access_code_can_be_typed_without_dashes_or_capitals(client):
    assert Device(client).enroll("RESCUER", " test resc code ").status_code == 200
    assert Device(client).enroll("RESCUER", "testresccode").status_code == 200
    assert Device(client).enroll("RESCUER", "testofficode").status_code == 403  # the other role's code
    assert Device(client).enroll("RESCUER", "--- ---").status_code == 403


def test_pull_reports_the_newest_number_so_a_reset_can_be_noticed(client):
    citizen = Device(client)
    push(citizen, citizen.message(protocol.MsgType.TEXT, {"text": "hello"}))
    answer = citizen.pull(cursor=10**12).json()  # a phone whose position is past the end
    assert answer["envelopes"] == []
    assert 0 < answer["latest"] < answer["cursor"]


def test_sos_is_visible_to_responders_and_its_author_only(client):
    author, stranger, rescuer = Device(client), Device(client), Device(client)
    assert rescuer.enroll("RESCUER", "TEST-RESC-CODE").status_code == 200
    sos = author.message(protocol.MsgType.SOS, {"category": "TRAPPED"})
    stored, = push(stranger, sos)  # a stranger acting as the internet gateway
    assert stored["status"] == "STORED"
    assert sos.id not in {env.id for env in pulled(stranger)}
    assert sos.id in {env.id for env in pulled(rescuer)}
    own = pulled(author)
    assert sos.id in {env.id for env in own}
    assert any(env.json_payload() == {"ref": sos.id, "kind": "CLOUD"} for env in own if env.type == protocol.MsgType.RECEIPT)
