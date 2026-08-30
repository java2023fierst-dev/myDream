package ru.mydream.em63.model;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** Одна строка поциклового отчёта — данные одной отливки. */
public final class ShotRecord {

    private final String machineId;
    private final Instant gatewayTime;
    private final Map<String, Object> values;
    private final LocalDateTime machineTime;
    private final Integer sequence;

    public ShotRecord(String machineId,
                      Instant gatewayTime,
                      Map<String, Object> values,
                      LocalDateTime machineTime,
                      Integer sequence) {
        this.machineId = machineId;
        this.gatewayTime = gatewayTime;
        this.values = Collections.unmodifiableMap(new LinkedHashMap<String, Object>(values));
        this.machineTime = machineTime;
        this.sequence = sequence;
    }

    public String getMachineId() {
        return machineId;
    }

    public Instant getGatewayTime() {
        return gatewayTime;
    }

    public Map<String, Object> getValues() {
        return values;
    }

    public LocalDateTime getMachineTime() {
        return machineTime;
    }

    public Integer getSequence() {
        return sequence;
    }

    /** Счётчик циклов машины — ключ, по которому обнаруживаются потерянные отливки. */
    public Integer getCycleCount() {
        Object raw = values.get("ActCntCyc");
        return raw instanceof Number ? Integer.valueOf(((Number) raw).intValue()) : null;
    }

    public Map<String, Object> toPayload() {
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("machine_id", machineId);
        payload.put("gateway_time", gatewayTime.toString());
        payload.put("machine_time",
                machineTime == null ? null : machineTime.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME));
        payload.put("sequence", sequence);
        payload.put("values", new LinkedHashMap<String, Object>(values));
        return payload;
    }
}
