package ru.mydream.em63;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.List;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import ru.mydream.em63.model.JobCommandResult;
import ru.mydream.em63.model.SessionResponse;
import ru.mydream.em63.protocol.EventSpec;
import ru.mydream.em63.protocol.GetIdSpec;
import ru.mydream.em63.protocol.JobFile;
import ru.mydream.em63.protocol.JobProtocol;
import ru.mydream.em63.protocol.ReportSpec;
import ru.mydream.em63.protocol.SessionCommand;
import ru.mydream.em63.protocol.SessionProtocol;
import ru.mydream.em63.protocol.SetSpec;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Тесты сессионного и представительского уровней EUROMAP 63. */
class ProtocolTest {

    @Test
    @DisplayName("имя файла сессии соответствует стандарту")
    void sessionFilenameFollowsStandard() {
        assertEquals("SESS0000.REQ", SessionProtocol.sessionFilename(0));
        assertEquals("SESS0003.RSP", SessionProtocol.sessionFilename(3, "rsp"));
        assertThrows(IllegalArgumentException.class, () -> SessionProtocol.sessionFilename(10_000));
    }

    @Test
    @DisplayName("файл-запрос сессии совпадает с примером из стандарта")
    void buildRequestMatchesSpecificationExample() {
        String text = SessionProtocol.buildRequest(Arrays.asList(
                SessionCommand.connect(0),
                SessionCommand.execute("\\\\sv1\\vol1\\mach03\\any.job", 1)));

        assertEquals("00000000 CONNECT;\n"
                + "00000001 EXECUTE \"\\\\sv1\\vol1\\mach03\\any.job\";\n", text);
    }

    @Test
    @DisplayName("разбор файла-запроса возвращает исходные команды")
    void parseRequestRoundTrip() {
        List<SessionCommand> commands = SessionProtocol.parseRequest(
                "00000001 EXECUTE \"commands\\report.job\"; // комментарий\n00000002 CONNECT;");

        assertEquals(2, commands.size());
        assertEquals("00000001", commands.get(0).getIdentifier());
        assertEquals("EXECUTE", commands.get(0).getCommand());
        assertEquals("commands\\report.job", commands.get(0).getArgument());
        assertEquals("CONNECT", commands.get(1).getCommand());
        assertNull(commands.get(1).getArgument());
    }

    @Test
    @DisplayName("в ответе сессии различаются успех и ошибка")
    void parseResponseHandlesMixedResults() {
        String text = "00000000 PROCESSED ;\n"
                + "00000001 ERROR 05 00000014 \"Job file not found.\" ;\n";

        List<SessionResponse> responses = SessionProtocol.parseResponse(text);

        assertEquals(2, responses.size());
        assertEquals("00000000", responses.get(0).getIdentifier());
        assertTrue(responses.get(0).isProcessed());
        assertTrue(responses.get(1).isFailed());
        assertEquals("00000014", responses.get(1).getErrorCode());
        assertEquals("Job file not found.", responses.get(1).getDescription());
    }

    @Test
    @DisplayName("сборка и разбор ответа сессии обратимы")
    void sessionResponseRoundTrip() {
        List<SessionResponse> original = Arrays.asList(
                SessionResponse.processed("00000000", "IMM-07"),
                SessionResponse.error("00000001", "05", "00000011", "bad"));

        List<SessionResponse> parsed =
                SessionProtocol.parseResponse(SessionProtocol.buildResponse(original));

        assertTrue(parsed.get(0).isProcessed());
        assertEquals("IMM-07", parsed.get(0).getInfo());
        assertTrue(parsed.get(1).isFailed());
        assertEquals("bad", parsed.get(1).getDescription());
    }

    @Test
    @DisplayName("команда REPORT формируется в синтаксисе стандарта")
    void reportSpecRendersStandardSyntax() {
        String rendered = ReportSpec.builder("spc", "\\\\server1\\vol1\\mach_10\\prot\\spc.dat")
                .parameters(Arrays.asList("DATE", "TIME", "COUNT", "ActCntCyc"))
                .cyclic("SHOT 1")
                .session(Integer.valueOf(1000))
                .build()
                .render();

        assertTrue(rendered.startsWith("REPORT spc APPEND \"\\\\server1"));
        assertTrue(rendered.contains("START IMMEDIATE"));
        assertTrue(rendered.contains("STOP NEVER"));
        assertTrue(rendered.contains("CYCLIC SHOT 1"));
        assertTrue(rendered.contains("SESSION 1000"));
        assertTrue(rendered.trim().endsWith("ActCntCyc;"));
    }

    @Test
    @DisplayName("разбор JOB-файла восстанавливает все команды")
    void parseJobFileRecoversAllCommands() {
        JobFile job = new JobFile("collect", "/work/collect.rsp")
                .add(ReportSpec.builder("spc", "/work/shots.dat")
                        .parameters(Arrays.asList("DATE", "TIME", "COUNT", "ActCntCyc", "ActTimCyc"))
                        .build())
                .add(EventSpec.alarms("alarms", "/work/alarms.dat", "APPEND"))
                .add(new GetIdSpec("/work/getid.dat"))
                .add(new SetSpec("SetTimMach", "10150019971201"));

        JobFile parsed = JobProtocol.parseJobFile(job.render());

        assertEquals("collect", parsed.getName());
        assertEquals("/work/collect.rsp", parsed.getResponsePath());
        assertEquals(4, parsed.getCommands().size());

        ReportSpec report = assertInstanceOf(ReportSpec.class, parsed.getCommands().get(0));
        assertEquals(Arrays.asList("DATE", "TIME", "COUNT", "ActCntCyc", "ActTimCyc"),
                report.getParameters());
        assertEquals("SHOT 1", report.getCyclic());

        EventSpec event = assertInstanceOf(EventSpec.class, parsed.getCommands().get(1));
        assertEquals("ALARMS", event.getEventType());
        assertEquals("APPEND", event.getMode());

        GetIdSpec getId = assertInstanceOf(GetIdSpec.class, parsed.getCommands().get(2));
        assertEquals("/work/getid.dat", getId.getTarget());

        SetSpec setter = assertInstanceOf(SetSpec.class, parsed.getCommands().get(3));
        assertEquals("SetTimMach", setter.getToken());
    }

    @Test
    @DisplayName("разбирается пример JOB-файла из текста стандарта")
    void parseJobFileAcceptsSpecificationExample() {
        String text = "JOB pd RESPONSE \"\\\\server1\\vol1\\mach_10\\pd.log\";\n"
                + "\n"
                + "REPORT spc\n"
                + "  APPEND \"\\\\server1\\vol1\\mach_10\\prot\\spc.dat\"\n"
                + "  START IMMEDIATE          // start the report immediate\n"
                + "  STOP NEVER               // no special stop condition\n"
                + "  CYCLIC SHOT 1            // record parameters every shot\n"
                + "  SESSION 1000             // record 1000 cycles\n"
                + "  PARAMETERS\n"
                + "    DATE,\n"
                + "    TIME,\n"
                + "    COUNT,\n"
                + "    ActCntCyc,\n"
                + "    ActCntCycRej,\n"
                + "    ActFrcClp;\n";

        JobFile job = JobProtocol.parseJobFile(text);
        ReportSpec report = assertInstanceOf(ReportSpec.class, job.getCommands().get(0));

        assertEquals("pd", job.getName());
        assertEquals(Integer.valueOf(1000), report.getSession());
        assertEquals("ActFrcClp", report.getParameters().get(report.getParameters().size() - 1));
        assertEquals("NEVER", report.getStop());
    }

    @Test
    @DisplayName("в ответе на задание различаются успех и ошибка")
    void parseJobResponseHandlesProcessedAndError() {
        String text = "COMMAND 1 PROCESSED \"JOB command\" 19971207 10:15:32\n"
                + "COMMAND 2 ERROR 06 00000016 \"DOWNLOAD operation denied.\" 19971207 11:35:13\n";

        List<JobCommandResult> results = JobProtocol.parseJobResponse(text);

        assertTrue(results.get(0).isProcessed());
        assertEquals("JOB command", results.get(0).getInfo());
        assertEquals(LocalDateTime.of(1997, 12, 7, 10, 15, 32), results.get(0).getTimestamp());
        assertTrue(results.get(1).isFailed());
        assertEquals("00000016", results.get(1).getErrorCode());
    }

    @Test
    @DisplayName("сборка и разбор ответа на задание обратимы")
    void jobResponseRoundTrip() {
        List<JobCommandResult> original = Arrays.asList(
                JobCommandResult.processed(1, "JOB command"),
                JobCommandResult.error(2, "denied", "06", "00000016"));

        List<JobCommandResult> parsed =
                JobProtocol.parseJobResponse(JobProtocol.buildJobResponse(original));

        assertEquals(1, parsed.get(0).getIndex());
        assertTrue(parsed.get(0).isProcessed());
        assertEquals(2, parsed.get(1).getIndex());
        assertFalse(parsed.get(1).isProcessed());
    }

    @Test
    @DisplayName("время для SetTimMach имеет формат HHMMSSYYYYMMDD")
    void formatMachineTimeUsesStandardPattern() {
        assertEquals("10150019971201",
                SessionProtocol.formatMachineTime(LocalDateTime.of(1997, 12, 1, 10, 15, 0)));
    }
}
