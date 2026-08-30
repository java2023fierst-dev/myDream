#!/usr/bin/env bash
#
# Установка шлюза EUROMAP 63 на промышленный компьютер (Debian/Ubuntu).
# Запускать от root на самом шлюзе. Скрипт идемпотентный: повторный запуск
# обновляет только jar и не трогает уже отредактированный config.yaml.
#
# Использование:
#   sudo ./install.sh [путь-к-em63-gateway.jar] [путь-к-config.yaml]

set -euo pipefail

JAR_SOURCE="${1:-target/em63-gateway.jar}"
CONFIG_SOURCE="${2:-deploy/config.duo7050.yaml}"

SERVICE_USER="em63"
INSTALL_DIR="/opt/em63"
CONFIG_DIR="/etc/em63"
STATE_DIR="/var/lib/em63"
SESSION_ROOT="/srv/em63"
UNIT_FILE="/etc/systemd/system/em63-gateway.service"

if [[ $EUID -ne 0 ]]; then
    echo "Запускать от root: sudo $0" >&2
    exit 1
fi

if [[ ! -f "$JAR_SOURCE" ]]; then
    echo "Не найден jar: $JAR_SOURCE" >&2
    echo "Соберите его командой: mvn package" >&2
    exit 1
fi

echo "==> Проверка Java"
if ! command -v java >/dev/null 2>&1; then
    echo "Java не установлена. Поставьте JRE 8 или новее, например:" >&2
    echo "    apt-get install -y openjdk-17-jre-headless" >&2
    exit 1
fi
java -version 2>&1 | head -1

echo "==> Учётная запись службы: $SERVICE_USER"
if ! id -u "$SERVICE_USER" >/dev/null 2>&1; then
    useradd --system --shell /usr/sbin/nologin --home-dir "$STATE_DIR" "$SERVICE_USER"
fi

echo "==> Каталоги"
install -d -o "$SERVICE_USER" -g "$SERVICE_USER" -m 0750 "$STATE_DIR"
install -d -o root -g root -m 0755 "$INSTALL_DIR" "$CONFIG_DIR"
install -d -o "$SERVICE_USER" -g "$SERVICE_USER" -m 0770 "$SESSION_ROOT"

# Каталог сессий на каждую машину. Смешивать машины в одном каталоге нельзя:
# они конфликтуют за пул номеров сессий MaxSessions.
for machine in duo-168659 duo-180598; do
    install -d -o "$SERVICE_USER" -g "$SERVICE_USER" -m 0770 "$SESSION_ROOT/$machine"
    install -d -o "$SERVICE_USER" -g "$SERVICE_USER" -m 0750 "$STATE_DIR/$machine"
done

echo "==> Установка jar"
install -o root -g root -m 0644 "$JAR_SOURCE" "$INSTALL_DIR/em63-gateway.jar"

echo "==> Конфигурация"
if [[ -f "$CONFIG_DIR/config.yaml" ]]; then
    echo "    $CONFIG_DIR/config.yaml уже есть — оставлен без изменений"
else
    install -o root -g "$SERVICE_USER" -m 0640 "$CONFIG_SOURCE" "$CONFIG_DIR/config.yaml"
    echo "    установлен из $CONFIG_SOURCE — обязательно проверьте пути и machine_id"
fi

echo "==> Служба systemd"
install -o root -g root -m 0644 deploy/em63-gateway.service "$UNIT_FILE"
systemctl daemon-reload
systemctl enable em63-gateway.service

cat <<EOF

Установка завершена.

Дальше:
  1. Проверьте $CONFIG_DIR/config.yaml (machine_id, session_dir, topic_prefix).
  2. Поднимите шару каталогов сессий: deploy/smb.conf.example
  3. Проверьте связь с машиной:
       sudo -u $SERVICE_USER java -jar $INSTALL_DIR/em63-gateway.jar connect \\
            --session-dir $SESSION_ROOT/duo-168659 --work-dir $STATE_DIR/duo-168659
  4. Запустите службу:
       systemctl start em63-gateway
       journalctl -u em63-gateway -f
EOF
