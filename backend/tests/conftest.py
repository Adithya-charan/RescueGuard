import base64
import os
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT))

# API tests run against the real Neon server but in a throwaway schema, never the app's own.
os.environ["DB_SCHEMA"] = "rg_test"

from cryptography.hazmat.primitives import serialization  # noqa: E402
from cryptography.hazmat.primitives.asymmetric import ec  # noqa: E402

_key = ec.generate_private_key(ec.SECP256R1())
os.environ["AUTHORITY_PRIVATE_KEY"] = base64.b64encode(
    _key.private_bytes(serialization.Encoding.DER, serialization.PrivateFormat.PKCS8, serialization.NoEncryption())
).decode()
os.environ["RESCUER_ENROLL_CODE"] = "TEST-RESC-CODE"
os.environ["OFFICER_ENROLL_CODE"] = "TEST-OFFI-CODE"
