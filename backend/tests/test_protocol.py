"""Kotlin <-> Python interoperability. Vectors come from the Android module's tests."""
import base64
import json
import time
from pathlib import Path

import pytest
from cryptography.hazmat.primitives import serialization
from cryptography.hazmat.primitives.asymmetric import ec

from app import protocol

REPO = Path(__file__).resolve().parents[2]
KOTLIN_VECTORS = REPO / "protocol" / "test_vectors.json"
PYTHON_VECTORS = REPO / "android" / "mesh" / "src" / "test" / "resources" / "python_vectors.json"


def b(value: str) -> bytes:
    return base64.b64decode(value)


@pytest.mark.skipif(not KOTLIN_VECTORS.exists(), reason="run :mesh:test first and copy the vectors")
def test_reads_verifies_and_decrypts_what_android_produced():
    v = json.loads(KOTLIN_VECTORS.read_text())
    authority, now = b(v["authorityPublic"]), v["now"]

    cert = protocol.Cert.decode(b(v["officerCert"]))
    assert cert.is_valid(authority, now, "global") and cert.role == protocol.Role.OFFICER

    env = protocol.Envelope.decode(b(v["sosEnvelope"]))
    assert env.id == v["sosId"]
    assert env.encode() == b(v["sosEnvelope"])
    assert protocol.check(env, authority, now).ok
    assert env.encrypted and env.json_payload() is None

    private = protocol.load_private(b(v["officerEncPrivate"]))
    plain = protocol.open_sealed(env.payload, private, b(v["officerEncPublic"]), env.aad())
    assert plain == v["sosPlaintext"].encode()


def test_tampering_is_rejected():
    key = ec.generate_private_key(ec.SECP256R1())
    now = int(time.time())
    env = protocol.Envelope.create(protocol.MsgType.TEXT, b'{"text":"hi"}', key, now)
    authority = protocol.public_der(ec.generate_private_key(ec.SECP256R1()))
    assert protocol.check(env, authority, now).ok
    data = bytearray(env.encode())
    data[len(data) // 2] ^= 1
    try:
        assert not protocol.check(protocol.Envelope.decode(bytes(data)), authority, now).ok
    except protocol.ProtocolError:
        pass
    assert protocol.check(env, authority, now + 80 * 3600).reason == "expired"


def test_writes_vectors_for_android():
    now = int(time.time())
    authority = ec.generate_private_key(ec.SECP256R1())
    rescuer_sign = ec.generate_private_key(ec.SECP256R1())
    rescuer_enc = ec.generate_private_key(ec.SECP256R1())
    cert = protocol.Cert.issue(authority, protocol.Role.RESCUER, "Python team", "*",
                               protocol.public_der(rescuer_sign), protocol.public_der(rescuer_enc),
                               now - 60, now + 3600)
    original = protocol.Envelope.create(protocol.MsgType.SOS, b"{}", rescuer_sign, now)
    receipt = protocol.cloud_receipt(authority, original, now)
    sealed = protocol.seal(b"from-python", [protocol.public_der(rescuer_enc)], b"aad-bytes")
    e = base64.b64encode
    PYTHON_VECTORS.parent.mkdir(parents=True, exist_ok=True)
    PYTHON_VECTORS.write_text(json.dumps({
        "now": now,
        "authorityPublic": e(protocol.public_der(authority)).decode(),
        "rescuerCert": e(cert.encoded).decode(),
        "cloudReceipt": e(receipt.encode()).decode(),
        "recipientPrivate": e(rescuer_enc.private_bytes(
            serialization.Encoding.DER, serialization.PrivateFormat.PKCS8, serialization.NoEncryption())).decode(),
        "recipientPublic": e(protocol.public_der(rescuer_enc)).decode(),
        "aad": e(b"aad-bytes").decode(),
        "sealed": e(sealed).decode(),
    }))
