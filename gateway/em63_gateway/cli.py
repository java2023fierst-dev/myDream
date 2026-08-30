"""Командный интерфейс шлюза."""

from __future__ import annotations

import argparse
import logging
import signal
import sys
import threading
from pathlib import Path

from .client import Em63Client
from .config import GatewayConfig
from .publisher import BufferedPublisher, JsonlPublisher, MqttPublisher, Publisher
from .runner import MachineCollector
from .simulator import MachineSimulator, SimulatorThread


def _build_publisher(config: GatewayConfig) -> Publisher:
    if config.mqtt.enabled:
        return BufferedPublisher(
            target=MqttPublisher(
                host=config.mqtt.host,
                port=config.mqtt.port,
                client_id=config.mqtt.client_id,
                username=config.mqtt.username,
                password=config.mqtt.password,
                tls=config.mqtt.tls,
                qos=config.mqtt.qos,
                status_topic=f"{config.topic_prefix}/gateway/status",
            )
        )
    path = config.jsonl_path or Path("./em63-output.jsonl")
    return BufferedPublisher(target=JsonlPublisher(path=path))


def command_run(args: argparse.Namespace) -> int:
    """Запустить сбор данных по конфигурации."""
    config = GatewayConfig.load(args.config)
    if not config.machines:
        print("в конфигурации не описано ни одной машины", file=sys.stderr)
        return 2

    publisher = _build_publisher(config)
    stop = threading.Event()

    def handle_signal(*_: object) -> None:
        stop.set()

    signal.signal(signal.SIGINT, handle_signal)
    signal.signal(signal.SIGTERM, handle_signal)

    collectors = [
        MachineCollector(config=machine, publisher=publisher, topic_prefix=config.topic_prefix)
        for machine in config.machines
    ]
    threads = [
        threading.Thread(target=collector.run, args=(stop,), daemon=True, name=collector.config.machine_id)
        for collector in collectors
    ]
    for thread in threads:
        thread.start()

    try:
        while not stop.is_set() and any(thread.is_alive() for thread in threads):
            stop.wait(1.0)
            if config.metrics_path:
                for collector in collectors:
                    collector.write_metrics_file(
                        config.metrics_path.with_name(
                            f"{config.metrics_path.stem}-{collector.config.machine_id}.prom"
                        )
                    )
    finally:
        stop.set()
        for thread in threads:
            thread.join(timeout=5.0)
        publisher.close()
    return 0


def command_getid(args: argparse.Namespace) -> int:
    """Выгрузить паспорт машины (список поддерживаемых параметров)."""
    client = Em63Client(
        session_dir=Path(args.session_dir),
        work_dir=Path(args.work_dir),
        max_sessions=args.max_sessions,
    )
    parameters = client.getid()
    for name, info in sorted(parameters.items()):
        writable = "RW" if info.writable else "RO"
        print(f"{name:28} {info.data_type} {writable} {info.unit:12} {info.description}")
    print(f"\nвсего параметров: {len(parameters)}", file=sys.stderr)
    return 0


def command_connect(args: argparse.Namespace) -> int:
    """Проверить связь с машиной командой CONNECT."""
    client = Em63Client(
        session_dir=Path(args.session_dir),
        work_dir=Path(args.work_dir),
        max_sessions=args.max_sessions,
    )
    ok = client.connect()
    print("связь есть" if ok else "машина не ответила")
    return 0 if ok else 1


def command_simulate(args: argparse.Namespace) -> int:
    """Запустить эмулятор машины в указанном каталоге сессий."""
    simulator = MachineSimulator(
        session_dir=Path(args.session_dir),
        machine_id=args.machine_id,
        cycle_time=args.cycle_time,
    )
    thread = SimulatorThread(simulator=simulator, cycle_period=args.cycle_period)
    thread.start()
    print(
        f"симулятор {simulator.machine_id} работает в {simulator.session_dir}, "
        "Ctrl+C для остановки"
    )
    try:
        while not thread.wait(1.0):
            pass
    except KeyboardInterrupt:
        pass
    finally:
        thread.stop()
    return 0


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="em63-gateway",
        description="Шлюз EUROMAP 63 для ТПА ENGEL CC200",
    )
    parser.add_argument("-v", "--verbose", action="store_true", help="подробный лог")
    subparsers = parser.add_subparsers(dest="command", required=True)

    run = subparsers.add_parser("run", help="запустить сбор данных")
    run.add_argument("-c", "--config", required=True, help="путь к config.yaml")
    run.set_defaults(handler=command_run)

    for name, handler, help_text in (
        ("getid", command_getid, "выгрузить паспорт машины"),
        ("connect", command_connect, "проверить связь с машиной"),
    ):
        sub = subparsers.add_parser(name, help=help_text)
        sub.add_argument("--session-dir", required=True, help="каталог сессий машины")
        sub.add_argument("--work-dir", default="./work", help="рабочий каталог шлюза")
        sub.add_argument("--max-sessions", type=int, default=4)
        sub.set_defaults(handler=handler)

    simulate = subparsers.add_parser("simulate", help="запустить эмулятор машины")
    simulate.add_argument("--session-dir", required=True)
    simulate.add_argument("--machine-id", default="IMM-SIM-01")
    simulate.add_argument("--cycle-time", type=float, default=12.0, help="время цикла, с")
    simulate.add_argument(
        "--cycle-period",
        type=float,
        default=1.0,
        help="как часто эмулятор выдаёт отливку в реальном времени, с",
    )
    simulate.set_defaults(handler=command_simulate)

    return parser


def main(argv: list[str] | None = None) -> int:
    parser = build_parser()
    args = parser.parse_args(argv)
    logging.basicConfig(
        level=logging.DEBUG if args.verbose else logging.INFO,
        format="%(asctime)s %(levelname)-7s %(name)s: %(message)s",
    )
    return int(args.handler(args))


if __name__ == "__main__":
    raise SystemExit(main())
