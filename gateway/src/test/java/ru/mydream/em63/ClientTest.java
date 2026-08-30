package ru.mydream.em63;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.util.Collections;
import java.util.Map;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import ru.mydream.em63.client.DatTailer;
import ru.mydream.em63.client.Em63Client;
import ru.mydream.em63.model.Em63Exception;
import ru.mydream.em63.model.NoFreeSessionException;
import ru.mydream.em63.model.ParameterInfo;
import ru.mydream.em63.model.SessionTimeoutException;
import ru.mydream.em63.protocol.JobCommand;
import ru.mydream.em63.protocol.SessionCommand;
import ru.mydream.em63.protocol.SessionProtocol;
import ru.mydream.em63.protocol.SetSpec;
import ru.mydream.em63.simulator.MachineSimulator;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Тесты клиента каталога сессий и чтения файлов данных. */
class ClientTest {

    @TempDir
    Path tempDir;

    private MachineSimulator simulator;
    private Em63Client client;

    @BeforeEach
    void setUp() {
        simulator = new MachineSimulator(tempDir.resolve("session"), "IMM-TEST");
        client = Em63Client.builder(simulator.getSessionDir(), tempDir.resolve("work"))
                .maxSessions(4)
                .responseTimeoutMillis(2_000L)
                .pollIntervalMillis(10L)
                .build();
    }

    @Test
    @DisplayName("занятые номера сессий пропускаются")
    void acquireSessionNumberSkipsOccupiedSlots() throws IOException {
        touch(client.getSessionDir().resolve(SessionProtocol.sessionFilename(0, "REQ")));
        touch(client.getSessionDir().resolve(SessionProtocol.sessionFilename(1, "RSP")));

        assertEquals(2, client.acquireSessionNumber());
    }

    @Test
    @DisplayName("исчерпанный пул сессий даёт понятную ошибку")
    void acquireSessionNumberFailsWhenPoolExhausted() throws IOException {
        for (int number = 0; number < client.getMaxSessions(); number++) {
            touch(client.getSessionDir().resolve(SessionProtocol.sessionFilename(number, "REQ")));
        }

        assertThrows(NoFreeSessionException.class, () -> client.acquireSessionNumber());
    }

    @Test
    @DisplayName("без ответа машины сессия завершается по таймауту")
    void runSessionTimesOutWithoutMachine() {
        assertThrows(SessionTimeoutException.class,
                () -> client.runSession(Collections.singletonList(SessionCommand.connect(0))));
    }

    @Test
    @DisplayName("после таймаута файл-запрос убирается")
    void runSessionCleansUpAfterTimeout() throws IOException {
        assertThrows(SessionTimeoutException.class,
                () -> client.runSession(Collections.singletonList(SessionCommand.connect(0))));

        assertEquals(0, countSessionFiles());
    }

    @Test
    @DisplayName("CONNECT к симулятору проходит")
    void connectAgainstSimulator() {
        assertTrue(SimulatorDriver.drive(simulator, client::connect).booleanValue());
    }

    @Test
    @DisplayName("GETID возвращает паспорт машины")
    void getIdReturnsMachinePassport() {
        Map<String, ParameterInfo> parameters = SimulatorDriver.drive(simulator, client::getId);

        assertTrue(parameters.containsKey("ActCntCyc"));
        assertEquals("Cycles", parameters.get("ActCntCyc").getUnit());
        assertTrue(parameters.get("SetTimCyc").isWritable());
        assertFalse(parameters.get("ActCntCyc").isWritable());
    }

    @Test
    @DisplayName("после обмена в каталоге сессий не остаётся файлов")
    void sessionFilesAreRemovedAfterExchange() throws IOException {
        SimulatorDriver.drive(simulator, client::connect);

        assertEquals(0, countSessionFiles());
    }

    @Test
    @DisplayName("запись в машину запрещена, пока явно не разрешена")
    void writesAreRejectedUnlessExplicitlyAllowed() {
        Em63Exception error = assertThrows(Em63Exception.class, () -> client.execute(
                Collections.<JobCommand>singletonList(new SetSpec("SetTimCyc", Double.valueOf(11.0d))),
                "setter"));

        assertTrue(error.getMessage().contains("allowWrites"));
    }

    @Test
    @DisplayName("уборка удаляет только устаревшие файлы сессий")
    void cleanupStaleSessionsRemovesOnlyOldFiles() throws IOException {
        Path fresh = client.getSessionDir().resolve(SessionProtocol.sessionFilename(0, "REQ"));
        Path stale = client.getSessionDir().resolve(SessionProtocol.sessionFilename(1, "RSP"));
        touch(fresh);
        touch(stale);
        Files.setLastModifiedTime(stale,
                FileTime.fromMillis(System.currentTimeMillis() - 3_600_000L));

        assertEquals(1, client.cleanupStaleSessions(300L));
        assertTrue(Files.exists(fresh));
        assertFalse(Files.exists(stale));
    }

    @Test
    @DisplayName("чтение отчёта возвращает только новые полные строки")
    void tailerReturnsOnlyNewCompleteLines() throws IOException {
        Path path = tempDir.resolve("shots.dat");
        write(path, "A,B\n1,2\n");
        DatTailer tailer = new DatTailer(path, DatTailer.Mode.APPEND);

        assertEquals("A,B\n1,2\n", tailer.readNew());
        assertEquals("", tailer.readNew());

        append(path, "3,4\n5,6\n");
        assertEquals("A,B\n3,4\n5,6\n", tailer.readNew());
    }

    @Test
    @DisplayName("недописанная строка отчёта не отдаётся до появления перевода строки")
    void tailerIgnoresPartiallyWrittenLine() throws IOException {
        Path path = tempDir.resolve("shots.dat");
        write(path, "A,B\n");
        DatTailer tailer = new DatTailer(path, DatTailer.Mode.APPEND);
        tailer.readNew();

        append(path, "7,");
        assertEquals("", tailer.readNew());

        append(path, "8\n");
        assertEquals("A,B\n7,8\n", tailer.readNew());
    }

    @Test
    @DisplayName("перезапись файла той же длины детектируется по содержимому")
    void tailerHandlesRewriteOfIdenticalLength() throws IOException {
        Path path = tempDir.resolve("status.dat");
        write(path, "ActStsMach 0A000\n");
        DatTailer tailer = new DatTailer(path, DatTailer.Mode.REWRITE);

        assertTrue(tailer.readNew().contains("0A000"));

        write(path, "ActStsMach 0S001\n");
        assertTrue(tailer.readNew().contains("0S001"));
    }

    @Test
    @DisplayName("неизменившийся снимок повторно не отдаётся")
    void tailerSkipsUnchangedSnapshot() throws IOException {
        Path path = tempDir.resolve("status.dat");
        write(path, "ActStsMach 0A000\n");
        DatTailer tailer = new DatTailer(path, DatTailer.Mode.REWRITE);

        assertFalse(tailer.readNew().isEmpty());
        assertEquals("", tailer.readNew());

        write(path, "ActStsMach 0A000\n");
        assertEquals("", tailer.readNew());
    }

    private int countSessionFiles() throws IOException {
        try (java.util.stream.Stream<Path> files = Files.list(client.getSessionDir())) {
            return (int) files
                    .filter(path -> path.getFileName().toString().startsWith("SESS"))
                    .count();
        }
    }

    private static void touch(Path path) throws IOException {
        Files.createDirectories(path.getParent());
        Files.write(path, "x".getBytes(StandardCharsets.ISO_8859_1));
    }

    private static void write(Path path, String content) throws IOException {
        Files.write(path, content.getBytes(StandardCharsets.ISO_8859_1));
    }

    private static void append(Path path, String content) throws IOException {
        Files.write(path, content.getBytes(StandardCharsets.ISO_8859_1),
                StandardOpenOption.CREATE, StandardOpenOption.APPEND);
    }
}
