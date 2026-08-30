"""Референсный шлюз EUROMAP 63 для ТПА ENGEL с управлением CC200.

Модули:
  * :mod:`em63_gateway.protocol` — сессионный и представительский уровни
  * :mod:`em63_gateway.parser` — прикладной уровень (.DAT, MACHINE.INI)
  * :mod:`em63_gateway.client` — клиент каталога сессий машины
  * :mod:`em63_gateway.normalize` — приведение к модели данных мониторинга
  * :mod:`em63_gateway.runner` — сбор данных и публикация
  * :mod:`em63_gateway.simulator` — эмулятор машины для проверки без оборудования
"""

from .client import DatTailer, Em63Client
from .config import GatewayConfig, MachineConfig
from .health import Metrics
from .models import (
    AlarmEvent,
    Em63Error,
    MachineStatus,
    NoFreeSession,
    ParameterInfo,
    SessionTimeout,
    ShotRecord,
)
from .normalize import decode_machine_status
from .publisher import BufferedPublisher, JsonlPublisher, MqttPublisher
from .runner import MachineCollector
from .simulator import MachineSimulator, SimulatorThread

__version__ = "0.1.0"

__all__ = [
    "AlarmEvent",
    "BufferedPublisher",
    "DatTailer",
    "Em63Client",
    "Em63Error",
    "GatewayConfig",
    "JsonlPublisher",
    "MachineCollector",
    "MachineConfig",
    "MachineSimulator",
    "MachineStatus",
    "Metrics",
    "MqttPublisher",
    "NoFreeSession",
    "ParameterInfo",
    "SessionTimeout",
    "ShotRecord",
    "SimulatorThread",
    "decode_machine_status",
    "__version__",
]
