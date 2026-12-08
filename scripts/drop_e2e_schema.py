"""Removes the throwaway schema made by scripts/e2e.ps1. Refuses to touch any other schema."""
import os
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent / "backend"))
os.environ["DB_SCHEMA"] = "rg_e2e"

from sqlalchemy import text  # noqa: E402

from app import db  # noqa: E402
from app.config import get_settings  # noqa: E402

assert get_settings().db_schema == "rg_e2e", "refusing to drop a schema other than rg_e2e"
with db.engine().begin() as conn:
    conn.execute(text("DROP SCHEMA IF EXISTS rg_e2e CASCADE"))
print("test schema rg_e2e removed")
