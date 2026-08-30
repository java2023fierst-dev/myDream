package ru.mydream.em63.model;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

/** Запись журнала аварий (команда EVENT ALARMS). */
public final class AlarmEvent {

    private final String machineId;
    private final Instant gatewayTime;
    private final int index;
    private final boolean active;
    private final String code;
    private final String text;
    private final LocalDateTime machineTime;
    private final Integer cycleCount;

    public AlarmEvent(String machineId,
                      Instant gatewayTime,
                      int index,
                      boolean active,
                      String code,
                      String text,
                      LocalDateTime machineTime,
                      Integer cycleCount) {
        this.machineId = machineId;
        this.gatewayTime = gatewayTime;
        this.index = index;
        this.active = active;
        this.code = code;
        this.text = text;
        this.machineTime = machineTime;
        this.cycleCount = cycleCount;
    }

    public String getMachineId() {
        return machineId;
    }

    public Instant getGatewayTime() {
        return gatewayTime;
    }

    public int getIndex() {
        return index;
    }

    public boolean isActive() {
        return active;
    }

    public String getCode() {
        return code;
    }

    public String getText() {
        return text;
    }

    public LocalDateTime getMachineTime() {
        return machineTime;
    }

    public Integer getCycleCount() {
        return cycleCount;
    }

    public Map<String, Object> toPayload() {
        Map<String, Object> payload = new LinkedHashMap<String, Object>();
        payload.put("machine_id", machineId);
        payload.put("gateway_time", gatewayTime.toString());
        payload.put("machine_time",
                machineTime == null ? null : machineTime.format(DateTimeFormatter.ISO_LOCAL_DATE_TIME));
        payload.put("index", Integer.valueOf(index));
        payload.put("active", Boolean.valueOf(active));
        payload.put("code", code);
        payload.put("text", text);
        payload.put("cycle_count", cycleCount);
        return payload;
    }
}
