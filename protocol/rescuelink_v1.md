# RescueLink protocol, version 1

Implemented twice and kept byte-compatible: Kotlin (`android/mesh`) and Python (`backend/app/protocol.py`).
Shared test vectors: `protocol/test_vectors.json`. All integers are big-endian.

Notation: `u8/u16/u32/u64` integers, `raw(n)` fixed bytes, `bytes8` and `bytes16` are a length
(u8 or u16) followed by that many bytes, `str8` is `bytes8` of UTF-8.

## Keys

- ECDSA P-256 with SHA-256 for signatures; public keys are X.509 SubjectPublicKeyInfo (DER).
- A second P-256 key pair for ECDH (encryption).
- `keyId` = first 8 bytes of SHA-256(public key DER).
- Only platform primitives are used. The design has **not** been independently audited.

## Envelope

Signed by its origin and forwarded byte for byte.

```
body:
  u8      version = 1
  u8      type            1 SOS, 2 ALERT, 3 RECEIPT, 4 STATUS, 5 FIELD_REPORT, 6 BEACON, 7 TEXT
  u8      flags           bit 0: payload is encrypted
  raw(16) msgId           random
  str8    incidentId
  bytes8  senderPub
  bytes16 certificate     empty for citizens
  raw(8)  recipientKeyId  all zero = broadcast
  u64     createdAt       Unix seconds
  u64     expiresAt
  u8      maxHops         1..10
  bytes16 payload         JSON, or the sealed form below
envelope = body || bytes8 signature(body)
id       = first 16 bytes of SHA-256(body)
```

Limits: payload 4096 bytes, envelope 6000 bytes, lifetime at most 72 hours.

Default lifetimes: SOS, FIELD_REPORT, TEXT 30 min; STATUS, RECEIPT 2 h; BEACON 12 h; ALERT 24 h.

## Sealed payload (encryption to named recipients, at most 16)

```
u8 1 | bytes8 ephemeralPub | u8 n | n × (raw(8) recipientKeyId | bytes8 wrappedKey) | raw(12) nonce | bytes16 ciphertext
```

- A random 32-byte content key encrypts the payload with AES-256-GCM.
  AAD = `u8 type | raw(16) msgId | str8 incidentId | bytes8 senderPub`.
- For each recipient: `wrapKey = HKDF-SHA256(ikm = ECDH(ephemeral, recipient),
  salt = ephemeralPub || recipientPub, info = "rescuelink-v1 wrap")`, and the content key is
  AES-256-GCM encrypted under it with a zero nonce (the wrap key is unique per ephemeral and recipient)
  and AAD = ephemeralPub.

Encrypted messages are never downgraded silently. If no verified responder key is known, the app asks
the user, and a public SOS omits name and phone number.

## Responder certificate

```
body = u8 1 | u8 role (1 RESCUER, 2 OFFICER) | str8 name | str8 incident ("*" = any)
     | bytes16 signPub | bytes16 encPub | u64 notBefore | u64 notAfter
certificate = bytes16 body | bytes8 authoritySignature(body)
```

The authority public key is built into the app, so certificates verify with no network.

## Acceptance rules (every node and the server)

Reject: oversized payload, hop limit outside 1..10, lifetime ≤ 0 or > 72 h, expired, created more than
24 h in the future, bad signature, ALERT from anyone but an officer or the authority, BEACON from a citizen.

## Receipts: three different facts

| Fact | Evidence | Shown as |
|---|---|---|
| Custody | a neighbour's `Ack STORED` | "Received by N nearby phone(s), not yet by a rescue team" |
| Destination | signed RECEIPT `DESTINATION` from a certified responder (or the addressed key) | "Received by a rescue team" |
| Cloud | signed RECEIPT `CLOUD` from the authority key | "Received by the control room" |

## Link layer

A link is one BLE connection. Service `5e1c0001-7a2b-4c3d-9e8f-52474149ab01`;
central → peripheral by write-with-response on `…0002`, peripheral → central by indication on `…0003`.
The advertisement carries only the service UUID and a random per-session node id.

Frames fit the negotiated MTU (down to 20 bytes):

```
u8 0xF1 | u16 transferId | u16 index | u16 count | chunk
```

The reassembled data is `packet || u32 CRC32(packet)`. Limits: 8 KiB per packet, 4 concurrent
transfers per link, 15 s reassembly timeout.

Packets:

```
1 Hello      u8 protocol | raw(8) nodeId
2 Inventory  u8 n (≤64) | n × raw(16) id
3 Want       u8 n (≤64) | n × raw(16) id
4 Data       u8 hopsLeft | bytes16 envelope
5 Ack        raw(16) id | u8 status   0 STORED, 1 ALREADY_HAVE, 2 REJECTED, 3 BUSY
```

## Sync behaviour

- On connect: Hello, then Inventory of live messages with hops left, most urgent first.
- The receiver asks (`Want`) only for ids it does not hold; ids are remembered after expiry for 24 h so
  old messages are not accepted again.
- One data packet in flight per neighbour (stop and wait), ordered by priority; 3 attempts.
- Hello and Inventory repeat every 30 s, which repairs lost packets.
- Quotas: 120 new messages per minute per neighbour, 40 live messages per sender, 600 in total
  (doubled for SOS and ALERT).
- The remaining hop count travels outside the signature. A malicious relay could raise it, but never
  above `maxHops - 1`, which is signed.
