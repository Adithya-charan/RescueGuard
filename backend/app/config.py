from functools import lru_cache
from pathlib import Path

from pydantic_settings import BaseSettings, SettingsConfigDict

ENV_FILE = Path(__file__).resolve().parent.parent / ".env"


class Settings(BaseSettings):
    model_config = SettingsConfigDict(env_file=ENV_FILE, extra="ignore")

    database_url: str
    db_schema: str = "rescuegrid"
    openweather_api_key: str = ""
    windy_api_key: str = ""
    # Base64 PKCS8 of the P-256 authority key; created by `python -m app.keys`.
    authority_private_key: str = ""
    rescuer_enroll_code: str = ""
    officer_enroll_code: str = ""
    cert_days: int = 30

    @property
    def sqlalchemy_url(self) -> str:
        return self.database_url.replace("postgresql://", "postgresql+psycopg://", 1)


@lru_cache
def get_settings() -> Settings:
    return Settings()
