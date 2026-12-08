"""RescueLink protocol v1, server side. Mirrors android/mesh byte for byte (see protocol/rescuelink_v1.md)."""
from __future__ import annotations

import hashlib
import hmac
import json
import os
import struct
from dataclasses import dataclass
from enum import IntEnum

from cryptography.exceptions import InvalidSignature, InvalidTag
from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

VERSION = 1
MAX_PAYLOAD = 4096
MAX_ENCODED = 6000
BROADCAST = bytes(8)
WRAP_INFO = b"rescuelink-v1 wrap"


class MsgType(IntEnum):
    SOS = 1
    ALERT = 2
    RECEIPT = 3
    STATUS = 4
    FIELD_REPORT = 5
    BEACON = 6
    TEXT = 7


class Role(IntEnum):
    CITIZEN = 0
    RESCUER = 1
    OFFICER = 2


class ProtocolError(ValueError):
    pass


class Reader:
    def __init__(self, data: bytes):
        self.data, self.pos = data, 0

    def raw(self, n: int) -> bytes:
        if n < 0 or len(self.data) - self.pos < n:
            raise ProtocolError("truncated input")
        out = self.data[self.pos : self.pos + n]
        self.pos += n
        return out

    def u8(self) -> int:
        return self.raw(1)[0]

    def u16(self) -> int:
        return struct.unpack(">H", self.raw(2))[0]

    def u64(self) -> int:
        return struct.unpack(">q", self.raw(8))[0]

    def bytes8(self) -> bytes:
        return self.raw(self.u8())

    def bytes16(self) -> bytes:
        return self.raw(self.u16())

    def str8(self) -> str:
        try:
            return self.bytes8().decode("utf-8")
        except UnicodeDecodeError as exc:
            raise ProtocolError("invalid text") from exc

    def end(self) -> None:
        if self.pos != len(self.data):
            raise ProtocolError("unexpected trailing bytes")


def _u8(v: int) -> bytes:
    return struct.pack(">B", v)


def _u64(v: int) -> bytes:
    return struct.pack(">q", v)


def _b8(b: bytes) -> bytes:
    return _u8(len(b)) + b


def _b16(b: bytes) -> bytes:
    return struct.pack(">H", len(b)) + b


# ------------------------------------------------------------------ primitives

def public_der(key: ec.EllipticCurvePrivateKey | ec.EllipticCurvePublicKey) -> bytes:
    public = key.public_key() if isinstance(key, ec.EllipticCurvePrivateKey) else key
    return public.public_bytes(serialization.Encoding.DER, serialization.PublicFormat.SubjectPublicKeyInfo)


def load_public(der: bytes) -> ec.EllipticCurvePublicKey:
    try:
        key = serialization.load_der_public_key(der)
    except Exception as exc:
        raise ProtocolError("invalid public key") from exc
    if not isinstance(key, ec.EllipticCurvePublicKey) or not isinstance(key.curve, ec.SECP256R1):
        raise ProtocolError("public key is not P-256")
    return key


def load_private(pkcs8: bytes) -> ec.EllipticCurvePrivateKey:
    return serialization.load_der_private_key(pkcs8, password=None)


def key_id(der: bytes) -> bytes:
    return hashlib.sha256(der).digest()[:8]


def sign(private: ec.EllipticCurvePrivateKey, data: bytes) -> bytes:
    return private.sign(data, ec.ECDSA(hashes.SHA256()))


def verify(public: bytes, data: bytes, signature: bytes) -> bool:
    try:
        load_public(public).verify(signature, data, ec.ECDSA(hashes.SHA256()))
        return True
    except (InvalidSignature, ProtocolError, ValueError):
        return False


def _hkdf(ikm: bytes, salt: bytes) -> bytes:
    prk = hmac.new(salt, ikm, hashlib.sha256).digest()
    return hmac.new(prk, WRAP_INFO + b"\x01", hashlib.sha256).digest()


def seal(plain: bytes, recipients: list[bytes], aad: bytes) -> bytes:
    eph = ec.generate_private_key(ec.SECP256R1())
    eph_pub = public_der(eph)
    content_key = os.urandom(32)
    out = _u8(1) + _b8(eph_pub) + _u8(len(recipients))
    for recipient in recipients:
        wrap_key = _hkdf(eph.exchange(ec.ECDH(), load_public(recipient)), eph_pub + recipient)
        out += key_id(recipient) + _b8(AESGCM(wrap_key).encrypt(bytes(12), content_key, eph_pub))
    nonce = os.urandom(12)
    return out + nonce + _b16(AESGCM(content_key).encrypt(nonce, plain, aad))


def open_sealed(sealed: bytes, private: ec.EllipticCurvePrivateKey, public: bytes, aad: bytes) -> bytes | None:
    try:
        r = Reader(sealed)
        if r.u8() != 1:
            return None
        eph_pub = r.bytes8()
        mine, wrapped = key_id(public), None
        for _ in range(r.u8()):
            kid, box = r.raw(8), r.bytes8()
            if kid == mine:
                wrapped = box
        nonce, body = r.raw(12), r.bytes16()
        r.end()
        if wrapped is None:
            return None
        wrap_key = _hkdf(private.exchange(ec.ECDH(), load_public(eph_pub)), eph_pub + public)
        content_key = AESGCM(wrap_key).decrypt(bytes(12), wrapped, eph_pub)
        return AESGCM(content_key).decrypt(nonce, body, aad)
    except (ProtocolError, InvalidTag, ValueError):
        return None


# ------------------------------------------------------------------ certificate

@dataclass(frozen=True)
class Cert:
    role: Role
    name: str
    incident: str
    sign_pub: bytes
    enc_pub: bytes
    not_before: int
    not_after: int
    body: bytes
    signature: bytes

    @property
    def encoded(self) -> bytes:
        return _b16(self.body) + _b8(self.signature)

    def is_valid(self, authority_pub: bytes, now: int, incident: str | None = None) -> bool:
        return (
            self.not_before <= now <= self.not_after
            and (self.incident == "*" or incident is None or self.incident == incident)
            and verify(authority_pub, self.body, self.signature)
        )

    @staticmethod
    def decode(data: bytes) -> "Cert":
        outer = Reader(data)
        body, signature = outer.bytes16(), outer.bytes8()
        outer.end()
        r = Reader(body)
        if r.u8() != 1:
            raise ProtocolError("unknown certificate version")
        try:
            role = Role(r.u8())
        except ValueError as exc:
            raise ProtocolError("unknown role") from exc
        cert = Cert(role, r.str8(), r.str8(), r.bytes16(), r.bytes16(), r.u64(), r.u64(), body, signature)
        r.end()
        return cert

    @staticmethod
    def issue(authority, role: Role, name: str, incident: str, sign_pub: bytes, enc_pub: bytes,
              not_before: int, not_after: int) -> "Cert":
        body = (
            _u8(1) + _u8(role) + _b8(name.encode()) + _b8(incident.encode())
            + _b16(sign_pub) + _b16(enc_pub) + _u64(not_before) + _u64(not_after)
        )
        return Cert(role, name, incident, sign_pub, enc_pub, not_before, not_after, body, sign(authority, body))


# ------------------------------------------------------------------ envelope

@dataclass(frozen=True)
class Envelope:
    type: MsgType
    encrypted: bool
    msg_id: bytes
    incident_id: str
    sender_pub: bytes
    cert_bytes: bytes
    recipient: bytes
    created_at: int
    expires_at: int
    max_hops: int
    payload: bytes
    body: bytes
    signature: bytes

    @property
    def id(self) -> str:
        return hashlib.sha256(self.body).digest()[:16].hex()

    @property
    def sender_key_id(self) -> str:
        return key_id(self.sender_pub).hex()

    def encode(self) -> bytes:
        return self.body + _b8(self.signature)

    def aad(self) -> bytes:
        return _u8(self.type) + self.msg_id + _b8(self.incident_id.encode()) + _b8(self.sender_pub)

    def json_payload(self) -> dict | None:
        """The payload as JSON, only when it is not encrypted."""
        if self.encrypted:
            return None
        try:
            value = json.loads(self.payload.decode("utf-8"))
        except (UnicodeDecodeError, json.JSONDecodeError):
            return None
        return value if isinstance(value, dict) else None

    @staticmethod
    def decode(data: bytes) -> "Envelope":
        if len(data) > MAX_ENCODED:
            raise ProtocolError("envelope too large")
        r = Reader(data)
        if r.u8() != VERSION:
            raise ProtocolError("unsupported protocol version")
        try:
            kind = MsgType(r.u8())
        except ValueError as exc:
            raise ProtocolError("unknown message type") from exc
        flags, msg_id, incident = r.u8(), r.raw(16), r.str8()
        sender_pub, cert_bytes, recipient = r.bytes8(), r.bytes16(), r.raw(8)
        created, expires, max_hops, payload = r.u64(), r.u64(), r.u8(), r.bytes16()
        body_len = r.pos
        signature = r.bytes8()
        r.end()
        return Envelope(kind, bool(flags & 1), msg_id, incident, sender_pub, cert_bytes, recipient,
                        created, expires, max_hops, payload, data[:body_len], signature)

    @staticmethod
    def create(kind: MsgType, payload: bytes, private: ec.EllipticCurvePrivateKey, now: int, *,
               incident_id: str = "global", cert: Cert | None = None, recipient: bytes = BROADCAST,
               lifetime: int = 7200, max_hops: int = 6, msg_id: bytes | None = None) -> "Envelope":
        sender = public_der(private)
        msg_id = msg_id or os.urandom(16)
        cert_bytes = cert.encoded if cert else b""
        body = (
            _u8(VERSION) + _u8(kind) + _u8(0) + msg_id + _b8(incident_id.encode()) + _b8(sender)
            + _b16(cert_bytes) + recipient + _u64(now) + _u64(now + lifetime) + _u8(max_hops) + _b16(payload)
        )
        return Envelope(kind, False, msg_id, incident_id, sender, cert_bytes, recipient, now, now + lifetime,
                        max_hops, payload, body, sign(private, body))


@dataclass(frozen=True)
class Verdict:
    ok: bool
    reason: str = ""
    role: Role = Role.CITIZEN


def check(env: Envelope, authority_pub: bytes, now: int) -> Verdict:
    """Same acceptance rules as Policy.check on Android."""
    if len(env.payload) > MAX_PAYLOAD:
        return Verdict(False, "payload too large")
    if not 1 <= env.max_hops <= 10:
        return Verdict(False, "hop limit out of range")
    if env.expires_at <= env.created_at or env.expires_at - env.created_at > 72 * 3600:
        return Verdict(False, "invalid lifetime")
    if now > env.expires_at:
        return Verdict(False, "expired")
    if env.created_at > now + 24 * 3600:
        return Verdict(False, "timestamp too far in the future")
    if not verify(env.sender_pub, env.body, env.signature):
        return Verdict(False, "bad signature")

    role = Role.CITIZEN
    if env.sender_pub == authority_pub:
        role = Role.OFFICER
    elif env.cert_bytes:
        try:
            cert = Cert.decode(env.cert_bytes)
            if cert.sign_pub == env.sender_pub and cert.is_valid(authority_pub, now, env.incident_id):
                role = cert.role
        except ProtocolError:
            pass
    if env.type == MsgType.ALERT and role != Role.OFFICER:
        return Verdict(False, "alerts require an officer credential")
    if env.type == MsgType.BEACON and role == Role.CITIZEN:
        return Verdict(False, "beacons require a responder credential")
    return Verdict(True, role=role)


def cloud_receipt(authority, original: Envelope, now: int) -> Envelope:
    payload = json.dumps({"ref": original.id, "kind": "CLOUD"}, separators=(",", ":")).encode()
    lifetime = min(max(original.expires_at - now, 7200), 72 * 3600)
    return Envelope.create(MsgType.RECEIPT, payload, authority, now, incident_id=original.incident_id,
                           recipient=key_id(original.sender_pub), lifetime=lifetime, max_hops=original.max_hops)
