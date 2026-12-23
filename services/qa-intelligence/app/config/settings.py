import os
from dataclasses import dataclass


@dataclass(frozen=True)
class Settings:
    kafka_bootstrap_servers: str
    profile: str

    @property
    def diagnostics_enabled(self) -> bool:
        return self.profile == "local"


def load_settings() -> Settings:
    servers = os.environ.get("KAFKA_BOOTSTRAP_SERVERS", "").strip()
    if not servers:
        raise RuntimeError("KAFKA_BOOTSTRAP_SERVERS is not set")
    return Settings(servers, os.environ.get("APP_PROFILE", "").strip())
