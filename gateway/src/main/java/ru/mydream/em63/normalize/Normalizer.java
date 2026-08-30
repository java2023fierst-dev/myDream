package ru.mydream.em63.normalize;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

import ru.mydream.em63.model.AlarmEvent;
import ru.mydream.em63.model.MachineStatus;
import ru.mydream.em63.model.ShotRecord;
import ru.mydream.em63.parser.DatParser;
import ru.mydream.em63.parser.Fields;
import ru.mydream.em63.parser.Timestamps;
import ru.mydream.em63.parser.Values;

/** Приведение данных машины к модели данных системы мониторинга. */
public final class Normalizer {

    private Normalizer() {
    }

    /**
     * Расшифровать поле ActStsMach (5 символов) в структуру состояния.
     *
     * <p>Позиции: питание / режим / вызов оператора / брак последнего цикла / авария.
     */
    public static MachineStatus decodeMachineStatus(String raw) {
        String field = padRight(Fields.unquote(raw == null ? "" : raw), 5);
        return new MachineStatus(
                field,
                field.charAt(0) == '0',
                modeOf(field.charAt(1)),
                field.charAt(2) == '2',
                field.charAt(3) == '1',
                field.charAt(4) == '1');
    }

    private static MachineStatus.Mode modeOf(char code) {
        switch (Character.toUpperCase(code)) {
            case 'A':
                return MachineStatus.Mode.AUTOMATIC;
            case 'S':
                return MachineStatus.Mode.SEMI_AUTOMATIC;
            case 'M':
                return MachineStatus.Mode.MANUAL;
            case 'U':
                return MachineStatus.Mode.SETUP;
            case 'H':
                return MachineStatus.Mode.HOLD_TO_RUN;
            case 'C':
                return MachineStatus.Mode.COMMISSIONING;
            case 'I':
                return MachineStatus.Mode.IDLE;
            default:
                return MachineStatus.Mode.UNKNOWN;
        }
    }

    /**
     * Собрать запись отливки из строки поциклового отчёта.
     *
     * <p>Поля DATE, TIME и COUNT — служебные: они задают время машины и порядковый
     * номер строки отчёта, поэтому в набор технологических значений не попадают.
     */
    public static ShotRecord buildShotRecord(String machineId,
                                             Map<String, Object> values,
                                             Instant gatewayTime) {
        Map<String, Object> payload = new LinkedHashMap<String, Object>(values);
        Object date = payload.remove("DATE");
        Object time = payload.remove("TIME");
        Object sequence = payload.remove("COUNT");

        LocalDateTime machineTime = null;
        if (date != null && time != null) {
            machineTime = Timestamps.parse(String.valueOf(date), String.valueOf(time));
        }

        return new ShotRecord(machineId, gatewayTime, payload, machineTime,
                Values.asInteger(sequence));
    }

    /** Собрать событие аварии из строки журнала. */
    public static AlarmEvent buildAlarmEvent(String machineId,
                                             DatParser.Event event,
                                             Instant gatewayTime) {
        return new AlarmEvent(
                machineId,
                gatewayTime,
                event.getIndex() == null ? 0 : event.getIndex().intValue(),
                event.isActive(),
                event.getCode(),
                event.getText(),
                event.getMachineTime(),
                event.getCycleCount());
    }

    /**
     * Число пропущенных отливок между двумя значениями счётчика циклов.
     *
     * <p>Сброс счётчика (например, после потери данных при севшей батарее) пропуском
     * не считается — иначе один сброс дал бы выброс на весь диапазон счётчика.
     */
    public static int detectShotGap(Integer previous, Integer current) {
        if (previous == null || current == null || current.intValue() <= previous.intValue()) {
            return 0;
        }
        return current.intValue() - previous.intValue() - 1;
    }

    private static String padRight(String value, int length) {
        StringBuilder builder = new StringBuilder(value);
        while (builder.length() < length) {
            builder.append('0');
        }
        return builder.substring(0, length);
    }
}
