from contextlib import contextmanager
from functools import lru_cache

from sqlalchemy import create_engine, text

from .config import get_settings


@lru_cache
def engine():
    return create_engine(
        get_settings().sqlalchemy_url,
        pool_size=5,
        max_overflow=5,
        pool_pre_ping=True,  # Neon suspends idle computes
        pool_recycle=300,
        # Neon's pooler runs in transaction mode, so server-side prepared statements are off.
        connect_args={"prepare_threshold": None, "connect_timeout": 15},
    )


@contextmanager
def transaction():
    """One bounded transaction with the app schema on the search path."""
    schema = get_settings().db_schema
    with engine().begin() as conn:
        conn.execute(text(f'SET LOCAL search_path TO "{schema}", public'))
        conn.execute(text("SET LOCAL statement_timeout = '10s'"))
        yield conn
