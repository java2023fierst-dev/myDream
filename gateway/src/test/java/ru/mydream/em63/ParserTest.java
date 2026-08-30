package ru.mydream.em63;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import ru.mydream.em63.model.AlarmEvent;
import ru.mydream.em63.model.MachineStatus;
import ru.mydream.em63.model.ParameterInfo;
import ru.mydream.em63.model.ShotRecord;
import ru.mydream.em63.normalize.Normalizer;
import ru.mydream.em63.parser.DatParser;
import ru.mydream.em63.parser.Fields;
import ru.mydream.em63.parser.Timestamps;
import ru.mydream.em63.parser.Values;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Тесты разбора файлов данных прикладного уровня. */
class ParserTest {

    @Test
    @DisplayName("отчёт разбирается по примеру из стандарта")
    void parseReportMatchesSpecificationExample() {
        String text = "DATE,TIME,COUNT,ActCntCyc,ActCntCycRej,ActFrcClp,@ActMyPara\n"
                + "19971208,10:15:50,1,1000,5,800.4,30.6\n"
                + "19971208,10:16:10,2,1001,5,800.3,30.2\n";

        DatParser.Report report = DatParser.parseReport(text);

        assertEquals("DATE", report.getHeader().get(0));
        assertEquals("@ActMyPara", report.getHeader().get(report.getHeader().size() - 1));
        assertEquals(2, report.getRecords().size());
        assertEquals(Long.valueOf(1000L), report.getRecords().get(0).get("ActCntCyc"));
        assertEquals(Double.valueOf(800.4d), report.getRecords().get(0).get("ActFrcClp"));
        assertEquals(Double.valueOf(30.2d), report.getRecords().get(1).get("@ActMyPara"));
    }

    @Test
    @DisplayName("оборванная последняя строка отчёта пропускается")
    void parseReportSkipsTruncatedTrailingRow() {
        String text = "DATE,TIME,COUNT,ActCntCyc\n"
                + "19971208,10:15:50,1,1000\n"
                + "19971208,10:16:1\n";

        assertEquals(1, DatParser.parseReport(text).getRecords().size());
    }

    @Test
    @DisplayName("статус в форме «токен значение»")
    void parseStatusTokenValueForm() {
        Map<String, Object> values = DatParser.parseStatus("ActStsMach 0A001\n");
        assertEquals(1, values.size());
        assertEquals("0A001", values.get("ActStsMach"));
    }

    @Test
    @DisplayName("статус в форме CSV берётся из последней строки")
    void parseStatusCsvFormTakesLastRow() {
        Map<String, Object> values =
                DatParser.parseStatus("ActStsMach,ActTmpOil\n0A000,44.1\n0S001,45.7\n");

        assertEquals("0S001", values.get("ActStsMach"));
        assertEquals(Double.valueOf(45.7d), values.get("ActTmpOil"));
    }

    @Test
    @DisplayName("журнал аварий разбирается по примеру из стандарта")
    void parseEventsMatchesSpecificationExample() {
        String text = "1,199701208,10:16:30,1002,1,0003,\"Value out of range\"\n"
                + "2,199701208,10:16:39,1002,0,0003,\"Value out of range\"\n";

        List<DatParser.Event> events = DatParser.parseEvents(text);

        assertEquals(2, events.size());
        assertTrue(events.get(0).isActive());
        assertFalse(events.get(1).isActive());
        assertEquals("0003", events.get(0).getCode());
        assertEquals("Value out of range", events.get(0).getText());
        assertEquals(Integer.valueOf(1002), events.get(0).getCycleCount());
    }

    @Test
    @DisplayName("GETID даёт паспорт параметров с единицами и правами записи")
    void parseGetIdReadsParameterPassport() {
        String text = "ActTimFill[1],N,3,1,0,\"Seconds\",\"Actual Fill Time for injection unit 1\"\n"
                + "SetTimCyc,N,3,1,1,\"Seconds\",\"Overall Cycle Time Setpoint\"\n"
                + "@SetMyBoolPara_1,B,1,0,1,\"\",\"First boolean parameter\"\n";

        Map<String, ParameterInfo> parameters = DatParser.parseGetId(text);

        assertEquals(3, parameters.size());
        assertTrue(parameters.get("ActTimFill[1]").isNumeric());
        assertFalse(parameters.get("ActTimFill[1]").isWritable());
        assertTrue(parameters.get("SetTimCyc").isWritable());
        assertEquals("Seconds", parameters.get("SetTimCyc").getUnit());
        assertEquals("B", parameters.get("@SetMyBoolPara_1").getDataType());
    }

    @Test
    @DisplayName("разделитель полей сохраняет индексы массивных параметров")
    void splitKeepsArrayIndicesIntact() {
        assertEquals(Arrays.asList("DATE", "TIME", "ActTmpBrlZn[1,1]", "SetDescMat[2,1]"),
                Fields.splitTrimmed("DATE,TIME,ActTmpBrlZn[1,1],SetDescMat[2,1]"));

        assertEquals(Arrays.asList("1", "\"текст, с запятой\"", "2"),
                Fields.splitTrimmed("1,\"текст, с запятой\",2"));
    }

    @Test
    @DisplayName("GETID разбирает имена массивных параметров с запятой в индексе")
    void parseGetIdHandlesArrayParameterNames() {
        String text = "ActTmpBrlZn[1,1],N,3,1,0,\"Celsius\",\"Barrel Zone 1 Actual Temperature\"\n"
                + "SetDescMat[2,1],A,256,0,1,\"\",\"Material Name\"\n";

        Map<String, ParameterInfo> parameters = DatParser.parseGetId(text);

        assertEquals(2, parameters.size());
        assertEquals("Celsius", parameters.get("ActTmpBrlZn[1,1]").getUnit());
        assertTrue(parameters.get("SetDescMat[2,1]").isWritable());
    }

    @Test
    @DisplayName("отчёт разбирает колонки с массивными параметрами")
    void parseReportHandlesArrayColumns() {
        String text = "DATE,TIME,COUNT,ActTmpBrlZn[1,1],ActTmpBrlZn[1,2]\n"
                + "19971208,10:15:50,1,215.4,228.1\n";

        DatParser.Report report = DatParser.parseReport(text);

        assertEquals(Arrays.asList("DATE", "TIME", "COUNT", "ActTmpBrlZn[1,1]", "ActTmpBrlZn[1,2]"),
                report.getHeader());
        assertEquals(Double.valueOf(228.1d), report.getRecords().get(0).get("ActTmpBrlZn[1,2]"));
    }

    @Test
    @DisplayName("GETID принимает записи, разделённые точкой с запятой")
    void parseGetIdAcceptsSemicolonSeparatedEntries() {
        String text = "ActTimCyc,N,3,1,0,\"Seconds\",\"Actual Cycle Time\";"
                + "ActFrcClp,N,5,1,0,\"KN\",\"Clamp Force\";";

        assertEquals(2, DatParser.parseGetId(text).size());
    }

    @Test
    @DisplayName("MACHINE.INI даёт каталог сессий и MaxSessions")
    void parseMachineIni() {
        String text = "[MACHINES]\n"
                + "1=mach_10\n"
                + "\n"
                + "[mach_10]\n"
                + "SESSIONPATH=\\\\sv1\\vol1\\mach_10\n"
                + "MAXSESSIONS=4\n";

        Map<String, Map<String, String>> machines = DatParser.parseMachineIni(text);

        assertEquals("\\\\sv1\\vol1\\mach_10", machines.get("mach_10").get("SESSIONPATH"));
        assertEquals("4", machines.get("mach_10").get("MAXSESSIONS"));
    }

    @Test
    @DisplayName("дата с лишней цифрой из примера стандарта разбирается")
    void parseTimestampToleratesNineDigitDate() {
        // В примерах стандарта встречается дата с лишним нулём: «199701208» вместо
        // «19971208» — соседние строки того же примера датированы 8 декабря 1997 г.
        assertEquals(LocalDateTime.of(1997, 12, 8, 10, 16, 30),
                Timestamps.parse("199701208", "10:16:30"));
        assertEquals(LocalDateTime.of(1997, 12, 8, 10, 16, 30),
                Timestamps.parse("19971208", "10:16:30"));
        assertNull(Timestamps.parse("bad", "10:16:30"));
    }

    @Test
    @DisplayName("значения приводятся к числам и строкам")
    void coerceDistinguishesNumbersAndText() {
        assertEquals(Long.valueOf(1000L), Values.coerce("1000"));
        assertEquals(Double.valueOf(800.4d), Values.coerce("800.4"));
        assertEquals("MOLD-1314", Values.coerce("\"MOLD-1314\""));
        assertNull(Values.coerce("  "));
    }

    @Test
    @DisplayName("ActStsMach расшифровывается по всем пяти позициям")
    void decodeMachineStatusAllPositions() {
        MachineStatus status = Normalizer.decodeMachineStatus("0A001");
        assertTrue(status.isPowered());
        assertEquals(MachineStatus.Mode.AUTOMATIC, status.getMode());
        assertFalse(status.isAssistanceRequired());
        assertFalse(status.isLastCycleBad());
        assertTrue(status.isAlarmActive());
        assertTrue(status.isProducing());

        MachineStatus stopped = Normalizer.decodeMachineStatus("1M210");
        assertFalse(stopped.isPowered());
        assertEquals(MachineStatus.Mode.MANUAL, stopped.getMode());
        assertTrue(stopped.isAssistanceRequired());
        assertTrue(stopped.isLastCycleBad());
        assertFalse(stopped.isProducing());
    }

    @Test
    @DisplayName("служебные поля DATE, TIME и COUNT выносятся из значений отливки")
    void buildShotRecordExtractsServiceFields() {
        Map<String, Object> values = new LinkedHashMap<String, Object>();
        values.put("DATE", Long.valueOf(19971208L));
        values.put("TIME", "10:15:50");
        values.put("COUNT", Long.valueOf(1L));
        values.put("ActCntCyc", Long.valueOf(1000L));
        values.put("ActTimCyc", Double.valueOf(12.1d));

        ShotRecord record = Normalizer.buildShotRecord("imm-07", values, Instant.EPOCH);

        assertEquals(Integer.valueOf(1), record.getSequence());
        assertEquals(Integer.valueOf(1000), record.getCycleCount());
        assertEquals(LocalDateTime.of(1997, 12, 8, 10, 15, 50), record.getMachineTime());
        assertEquals(2, record.getValues().size());
        assertTrue(record.getValues().containsKey("ActTimCyc"));
    }

    @Test
    @DisplayName("событие аварии собирается из разобранной строки журнала")
    void buildAlarmEventFromParsedRow() {
        DatParser.Event row = DatParser.parseEvents(
                "7,19971208,11:50:31,1103,1,0010,\"Clamping force too high\"\n").get(0);

        AlarmEvent event = Normalizer.buildAlarmEvent("imm-07", row, Instant.EPOCH);

        assertEquals(7, event.getIndex());
        assertTrue(event.isActive());
        assertEquals("0010", event.getCode());
        assertEquals("Clamping force too high", event.getText());
        assertEquals(Integer.valueOf(1103), event.getCycleCount());
    }

    @Test
    @DisplayName("сброс счётчика циклов не считается пропуском отливок")
    void detectShotGapIgnoresCounterReset() {
        assertEquals(0, Normalizer.detectShotGap(Integer.valueOf(100), Integer.valueOf(101)));
        assertEquals(4, Normalizer.detectShotGap(Integer.valueOf(100), Integer.valueOf(105)));
        assertEquals(0, Normalizer.detectShotGap(Integer.valueOf(100), Integer.valueOf(3)));
        assertEquals(0, Normalizer.detectShotGap(null, Integer.valueOf(5)));
    }
}
