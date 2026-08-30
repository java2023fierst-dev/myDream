package ru.mydream.em63.client;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Чтение файла данных .DAT.
 *
 * <p>Режим задаётся явно, потому что по содержимому файла его не определить:
 * отчёт REWRITE машина перезаписывает целиком и он может остаться той же длины
 * (например, статус {@code ActStsMach 0A000} → {@code 0S001}), а гранулярность
 * времени модификации на сетевых файловых системах слишком груба, чтобы на неё
 * опираться.
 *
 * <ul>
 *   <li>APPEND — инкрементальное чтение, возвращаются только полные строки;
 *   <li>REWRITE — чтение снимка целиком, повторно тот же снимок не отдаётся.
 * </ul>
 */
public final class DatTailer {

    /** Режим ведения файла отчёта машиной. */
    public enum Mode {
        APPEND,
        REWRITE
    }

    private final Path path;
    private final Mode mode;
    private long offset;
    private String header = "";
    private String lastSnapshot = "";

    public DatTailer(Path path) {
        this(path, Mode.APPEND);
    }

    public DatTailer(Path path, Mode mode) {
        this.path = path;
        this.mode = mode;
    }

    public Path getPath() {
        return path;
    }

    public Mode getMode() {
        return mode;
    }

    public String getHeader() {
        return header;
    }

    public long getOffset() {
        return offset;
    }

    /** Вернуть данные, появившиеся с прошлого чтения (вместе с заголовком). */
    public String readNew() {
        if (!Files.exists(path)) {
            return "";
        }
        try {
            return mode == Mode.REWRITE ? readSnapshot() : readAppended();
        } catch (IOException error) {
            throw new UncheckedIOException("не удалось прочитать " + path, error);
        }
    }

    private String readSnapshot() throws IOException {
        String content = new String(Files.readAllBytes(path), StandardCharsets.ISO_8859_1);
        if (content.equals(lastSnapshot)) {
            return "";
        }
        lastSnapshot = content;
        return content;
    }

    private String readAppended() throws IOException {
        if (Files.size(path) < offset) {
            offset = 0;
        }

        byte[] raw;
        try (RandomAccessFile file = new RandomAccessFile(path.toFile(), "r")) {
            file.seek(offset);
            int available = (int) Math.max(0L, file.length() - offset);
            raw = new byte[available];
            file.readFully(raw);
        }

        int lastNewline = lastIndexOf(raw, (byte) '\n');
        if (lastNewline < 0) {
            return "";
        }

        int length = lastNewline + 1;
        String chunk = new String(raw, 0, length, StandardCharsets.ISO_8859_1);
        boolean firstRead = offset == 0;
        offset += length;

        if (firstRead) {
            int newline = chunk.indexOf('\n');
            header = newline < 0 ? chunk : chunk.substring(0, newline);
            return chunk;
        }
        return header.isEmpty() ? chunk : header + "\n" + chunk;
    }

    /**
     * Обнулить файл данных, чтобы он не рос бесконечно в режиме APPEND.
     *
     * <p>Без ротации файл отчёта растёт непрерывно, и рано или поздно
     * заканчивается место на носителе машины или шлюза.
     */
    public void truncateSource() {
        if (mode == Mode.REWRITE || !Files.exists(path)) {
            return;
        }
        try {
            String content = header.isEmpty() ? "" : header + "\n";
            Files.write(path, content.getBytes(StandardCharsets.ISO_8859_1));
            offset = Files.size(path);
        } catch (IOException error) {
            throw new UncheckedIOException("не удалось усечь " + path, error);
        }
    }

    private static int lastIndexOf(byte[] data, byte value) {
        for (int i = data.length - 1; i >= 0; i--) {
            if (data[i] == value) {
                return i;
            }
        }
        return -1;
    }
}
