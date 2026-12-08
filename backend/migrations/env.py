from logging.config import fileConfig

from alembic import context
from sqlalchemy import create_engine, text
from sqlalchemy.pool import NullPool

from app.config import get_settings

if context.config.config_file_name:
    fileConfig(context.config.config_file_name)

settings = get_settings()
engine = create_engine(settings.sqlalchemy_url, poolclass=NullPool)

with engine.connect() as connection:
    connection.execute(text("CREATE EXTENSION IF NOT EXISTS postgis"))
    connection.execute(text(f'CREATE SCHEMA IF NOT EXISTS "{settings.db_schema}"'))
    # SET LOCAL keeps working behind Neon's transaction pooler.
    connection.commit()
    context.configure(connection=connection, version_table_schema=settings.db_schema)
    with context.begin_transaction():
        connection.execute(text(f'SET LOCAL search_path TO "{settings.db_schema}", public'))
        context.run_migrations()
    connection.commit()
