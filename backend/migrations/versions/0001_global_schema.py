"""Global message store, responder devices and audit log.

Revision ID: 0001
Revises:
"""
from alembic import op

revision = "0001"
down_revision = None
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.execute(
        """
        CREATE TABLE devices (
            key_id       text PRIMARY KEY,
            sign_pub     bytea NOT NULL,
            enc_pub      bytea NOT NULL,
            role         smallint NOT NULL,
            name         text NOT NULL,
            incident_id  text NOT NULL,
            cert         bytea NOT NULL,
            created_at   timestamptz NOT NULL DEFAULT now(),
            expires_at   timestamptz NOT NULL,
            revoked_at   timestamptz
        )
        """
    )
    op.execute(
        """
        CREATE TABLE messages (
            seq              bigserial PRIMARY KEY,
            incident_id      text NOT NULL,
            msg_id           bytea NOT NULL,
            body_id          text NOT NULL,
            type             smallint NOT NULL,
            sender_key_id    text NOT NULL,
            sender_role      smallint NOT NULL,
            recipient_key_id text NOT NULL,
            encrypted        boolean NOT NULL,
            envelope         bytea NOT NULL,
            receipt          bytea,
            created_at       timestamptz NOT NULL,
            expires_at       timestamptz NOT NULL,
            received_at      timestamptz NOT NULL DEFAULT now(),
            uploader_key_id  text NOT NULL,
            location         geography(Point, 4326),
            CONSTRAINT uq_messages_incident_msg UNIQUE (incident_id, msg_id)
        )
        """
    )
    op.execute("CREATE INDEX ix_messages_incident_seq ON messages (incident_id, seq)")
    op.execute("CREATE INDEX ix_messages_location ON messages USING gist (location)")
    op.execute(
        """
        CREATE TABLE audit_log (
            id      bigserial PRIMARY KEY,
            actor   text NOT NULL,
            action  text NOT NULL,
            detail  jsonb NOT NULL DEFAULT '{}'::jsonb,
            at      timestamptz NOT NULL DEFAULT now()
        )
        """
    )


def downgrade() -> None:
    op.execute("DROP TABLE audit_log")
    op.execute("DROP TABLE messages")
    op.execute("DROP TABLE devices")
