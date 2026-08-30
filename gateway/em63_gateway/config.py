"""Конфигурация шлюза (YAML)."""

from __future__ import annotations

from dataclasses import dataclass, field
from pathlib import Path
from typing import Any

DEFAULT_SHOT_PARAMETERS = [
    "ActCntCyc",
    "ActCntPrt",
    "ActCntCycRej",
    "ActCntPrtRej",
    "ActTimCyc",
    "SetTimCyc",
    "ActTimFill[1]",
    "ActTimPlst[1]",
    "ActStrCsh[1]",
    "ActPrsXfrHyd[1]",
    "ActPrsHldHydMax",
    "ActPrsMachHydMax",
    "ActSpdPlstAve[1]",
    "ActFrcClp",
    "ActTmpMlt",
    "ActTmpOil",
]

DEFAULT_STATUS_PARAMETERS = [
    "ActStsMach",
    "ActStsCyc",
    "ActCntCyc",
    "ActTmpOil",
    "ActTmpCab",
    "SetDescJob",
    "SetDescPrt",
    "SetDescMld",
    "SetRecMld",
    "SetDescOp",
]


@dataclass(slots=True)
class MachineConfig:
    """Одна машина: каталог сессий и состав снимаемых данных."""

    machine_id: str
    session_dir: Path
    work_dir: Path
    max_sessions: int = 4
    allow_writes: bool = False
    sync_clock: bool = False
    poll_interval: float = 1.0
    status_interval: int = 10
    response_timeout: float = 30.0
    stale_file_age: float = 300.0
    shot_parameters: list[str] = field(default_factory=lambda: list(DEFAULT_SHOT_PARAMETERS))
    status_parameters: list[str] = field(default_factory=lambda: list(DEFAULT_STATUS_PARAMETERS))

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> MachineConfig:
        return cls(
            machine_id=str(data["machine_id"]),
            session_dir=Path(data["session_dir"]),
            work_dir=Path(data.get("work_dir", f"/var/lib/em63/{data['machine_id']}")),
            max_sessions=int(data.get("max_sessions", 4)),
            allow_writes=bool(data.get("allow_writes", False)),
            sync_clock=bool(data.get("sync_clock", False)),
            poll_interval=float(data.get("poll_interval", 1.0)),
            status_interval=int(data.get("status_interval", 10)),
            response_timeout=float(data.get("response_timeout", 30.0)),
            stale_file_age=float(data.get("stale_file_age", 300.0)),
            shot_parameters=list(data.get("shot_parameters", DEFAULT_SHOT_PARAMETERS)),
            status_parameters=list(data.get("status_parameters", DEFAULT_STATUS_PARAMETERS)),
        )


@dataclass(slots=True)
class MqttConfig:
    enabled: bool = False
    host: str = "localhost"
    port: int = 1883
    client_id: str = "em63-gateway"
    username: str | None = None
    password: str | None = None
    tls: bool = False
    qos: int = 1


@dataclass(slots=True)
class GatewayConfig:
    """Корневая конфигурация шлюза."""

    topic_prefix: str = "plant/site/area/line"
    machines: list[MachineConfig] = field(default_factory=list)
    mqtt: MqttConfig = field(default_factory=MqttConfig)
    jsonl_path: Path | None = None
    metrics_path: Path | None = None

    @classmethod
    def from_dict(cls, data: dict[str, Any]) -> GatewayConfig:
        mqtt_data = dict(data.get("mqtt") or {})
        jsonl = data.get("jsonl_path")
        metrics = data.get("metrics_path")
        return cls(
            topic_prefix=str(data.get("topic_prefix", "plant/site/area/line")).rstrip("/"),
            machines=[MachineConfig.from_dict(item) for item in data.get("machines", [])],
            mqtt=MqttConfig(**mqtt_data) if mqtt_data else MqttConfig(),
            jsonl_path=Path(jsonl) if jsonl else None,
            metrics_path=Path(metrics) if metrics else None,
        )

    @classmethod
    def load(cls, path: str | Path) -> GatewayConfig:
        import yaml

        raw = Path(path).read_text(encoding="utf-8")
        return cls.from_dict(yaml.safe_load(raw) or {})
