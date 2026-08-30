"""Публикация данных наверх: MQTT, файл JSONL, буфер store-and-forward."""

from __future__ import annotations

import json
import logging
import threading
from collections import deque
from dataclasses import dataclass, field
from pathlib import Path
from typing import Any, Protocol

log = logging.getLogger(__name__)


class Publisher(Protocol):
    """Приёмник сообщений системы мониторинга."""

    def publish(self, topic: str, payload: dict[str, Any]) -> None: ...

    def close(self) -> None: ...


@dataclass(slots=True)
class JsonlPublisher:
    """Запись сообщений в файл JSON Lines — для отладки и приёмочных тестов."""

    path: Path
    _lock: threading.Lock = field(default_factory=threading.Lock, init=False)

    def publish(self, topic: str, payload: dict[str, Any]) -> None:
        line = json.dumps({"topic": topic, "payload": payload}, ensure_ascii=False)
        with self._lock:
            self.path.parent.mkdir(parents=True, exist_ok=True)
            with self.path.open("a", encoding="utf-8") as handle:
                handle.write(line + "\n")

    def close(self) -> None:
        return None


@dataclass(slots=True)
class MqttPublisher:
    """Публикация в брокер MQTT.

    QoS 1 и сохраняемая сессия выбраны намеренно: при кратковременном обрыве
    брокер не теряет подтверждённые сообщения. Last Will сообщает системе
    мониторинга о пропаже шлюза без ожидания таймаутов.
    """

    host: str
    port: int = 1883
    client_id: str = "em63-gateway"
    username: str | None = None
    password: str | None = None
    qos: int = 1
    tls: bool = False
    status_topic: str = "gateway/status"
    keepalive: int = 30
    _client: Any = field(default=None, init=False)

    def connect(self) -> None:
        try:
            from paho.mqtt import client as mqtt
        except ImportError as error:  # pragma: no cover - зависит от окружения
            raise RuntimeError(
                "для публикации в MQTT нужен пакет paho-mqtt: pip install paho-mqtt"
            ) from error

        client = mqtt.Client(client_id=self.client_id, clean_session=False)
        if self.username:
            client.username_pw_set(self.username, self.password)
        if self.tls:
            client.tls_set()
        client.will_set(self.status_topic, json.dumps({"online": False}), qos=1, retain=True)
        client.connect(self.host, self.port, keepalive=self.keepalive)
        client.loop_start()
        client.publish(self.status_topic, json.dumps({"online": True}), qos=1, retain=True)
        self._client = client

    def publish(self, topic: str, payload: dict[str, Any]) -> None:
        if self._client is None:
            self.connect()
        result = self._client.publish(
            topic, json.dumps(payload, ensure_ascii=False), qos=self.qos
        )
        if result.rc != 0:
            raise RuntimeError(f"MQTT publish вернул код {result.rc}")

    def close(self) -> None:
        if self._client is None:
            return
        self._client.publish(self.status_topic, json.dumps({"online": False}), qos=1, retain=True)
        self._client.loop_stop()
        self._client.disconnect()
        self._client = None


@dataclass(slots=True)
class BufferedPublisher:
    """Обёртка store-and-forward поверх любого приёмника.

    При недоступности приёмника сообщения копятся в очереди и досылаются при
    следующей успешной публикации. Переполнение очереди отбрасывает самые
    старые сообщения, чтобы шлюз не исчерпал память.
    """

    target: Publisher
    max_queue: int = 50_000
    _queue: deque[tuple[str, dict[str, Any]]] = field(default_factory=deque, init=False)
    _lock: threading.Lock = field(default_factory=threading.Lock, init=False)

    @property
    def queue_depth(self) -> int:
        with self._lock:
            return len(self._queue)

    def publish(self, topic: str, payload: dict[str, Any]) -> None:
        with self._lock:
            self._queue.append((topic, payload))
            while len(self._queue) > self.max_queue:
                self._queue.popleft()
        self.flush()

    def flush(self) -> int:
        """Попытаться отправить накопленное. Возвращает число отправленных."""
        sent = 0
        while True:
            with self._lock:
                if not self._queue:
                    return sent
                topic, payload = self._queue[0]
            try:
                self.target.publish(topic, payload)
            except Exception as error:  # noqa: BLE001 - приёмник любой природы
                log.warning("публикация отложена (%s), в очереди %d", error, self.queue_depth)
                return sent
            with self._lock:
                if self._queue:
                    self._queue.popleft()
            sent += 1

    def close(self) -> None:
        self.flush()
        self.target.close()
