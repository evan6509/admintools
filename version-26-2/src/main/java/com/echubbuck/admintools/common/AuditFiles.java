package com.echubbuck.admintools.common;

import com.google.gson.Gson;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Atomic JSON checkpoints and append-only UTF-8 logs. */
public final class AuditFiles {
    private AuditFiles() {}
    static final Gson JSON = new Gson();
    private static final long SEGMENT_SIZE = 64L << 20;

    public static void save(Path path, Object snapshot) throws IOException {
        Files.createDirectories(path.getParent());
        Path tmp = Files.createTempFile(path.getParent(), path.getFileName().toString(), ".tmp");
        try {
            try (var out = Files.newBufferedWriter(tmp)) {
                JSON.toJson(snapshot, out);
            }
            if (Files.exists(path)) {
                Path backup = path.resolveSibling(path.getFileName() + ".bak");
                Path copy = backup.resolveSibling(backup.getFileName() + ".tmp");
                Files.copy(path, copy, StandardCopyOption.REPLACE_EXISTING);
                replace(copy, backup);
            }
            replace(tmp, path);
        } finally {
            Files.deleteIfExists(tmp);
        }
    }

    private static void replace(Path from, Path to) throws IOException {
        try {
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException unsupported) {
            Files.move(from, to, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    public static IllegalStateException invalid(Path path, Exception cause) {
        // Keep the original in place so a second startup cannot treat the failure as a fresh install.
        try {
            if (Files.isRegularFile(path)) Files.copy(path, path.resolveSibling(path.getFileName() + ".invalid"),
                    StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException copyFailure) { cause.addSuppressed(copyFailure); }
        return new IllegalStateException("Refusing to overwrite invalid snapshot " + path, cause);
    }

    private static Path segment(Path path, int number) {
        return number == 0 ? path : path.resolveSibling(path.getFileName() + "." + number);
    }

    private static final Map<Path, Integer> latest = new WeakHashMap<>();

    private static synchronized int last(Path path) {
        int number = latest.getOrDefault(path, 0);
        while (Files.exists(segment(path, number + 1))) number++;
        latest.put(path, number);
        return number;
    }

    public static synchronized void append(Path path, Object value) throws IOException {
        Files.createDirectories(path.getParent());
        int number = last(path);
        Path target = segment(path, number);
        if (Files.exists(target) && Files.size(target) >= SEGMENT_SIZE) {
            target = segment(path, ++number);
            latest.put(path, number);
        }
        byte[] line = (JSON.toJson(value) + "\n").getBytes(StandardCharsets.UTF_8);
        try (var file = new RandomAccessFile(target.toFile(), "rw")) {
            if (file.length() != 0) {
                file.seek(file.length() - 1);
                if (file.read() != '\n') file.write('\n');
            }
            file.write(line);
        }
    }

    /** Read only the tail blocks needed for the requested container history. */
    public static <T> List<T> recent(Path path, Class<T> type, int limit) {
        var result = new ArrayList<T>();
        if (!Files.exists(path)) return result;
        byte[] block = new byte[8192];
        for (int number = last(path); number >= 0 && result.size() < limit; number--) {
            try (var file = new RandomAccessFile(segment(path, number).toFile(), "r")) {
                long end = file.length();
                var reversed = new ByteArrayOutputStream();
                while (end > 0 && result.size() < limit) {
                    int count = (int) Math.min(block.length, end);
                    end -= count;
                    file.seek(end);
                    file.readFully(block, 0, count);
                    for (int i = count - 1; i >= 0 && result.size() < limit; i--) {
                        if (block[i] != '\n') reversed.write(block[i]);
                        if (block[i] != '\n' && (end != 0 || i != 0)) continue;
                        byte[] bytes = reversed.toByteArray();
                        reversed.reset();
                        for (int a = 0, b = bytes.length - 1; a < b; a++, b--) {
                            byte swap = bytes[a]; bytes[a] = bytes[b]; bytes[b] = swap;
                        }
                        try {
                            T event = JSON.fromJson(new String(bytes, StandardCharsets.UTF_8), type);
                            if (event != null) result.add(event);
                        } catch (RuntimeException malformed) { /* isolate torn lines */ }
                    }
                }
            } catch (IOException e) { throw new UncheckedIOException(e); }
        }
        Collections.reverse(result);
        return result;
    }

    /** Derived, fixed-width UID offsets. Indexing runs on history readers, never on the append path. */
    static final class History {
        private final Path log;
        private final Path index;
        private static final int WIDTH = 16;

        History(Path log) {
            this.log = log;
            this.index = log.resolveSibling(log.getFileName() + ".index");
        }

        private Path offsets(String uid) {
            String canonical = UUID.fromString(uid).toString();
            return index.resolve(canonical.substring(0, 2)).resolve(canonical);
        }

        private void record(int number, long start, byte[] bytes) throws IOException {
            ItemMovementEvent event;
            Path path;
            try {
                event = JSON.fromJson(new String(bytes, StandardCharsets.UTF_8), ItemMovementEvent.class);
                if (event == null || event.action() == null || event.uid() == null) return;
                path = offsets(event.uid());
            } catch (RuntimeException malformed) { return; }
            Files.createDirectories(path.getParent());
            try (var file = new RandomAccessFile(path.toFile(), "rw")) {
                long end = file.length() / WIDTH * WIDTH;
                if (end > 0) {
                    file.seek(end - WIDTH);
                    int prior = file.readInt();
                    if (prior > number || prior == number && file.readLong() >= start) return;
                }
                file.seek(end);
                file.writeInt(number);
                file.writeLong(start);
                file.writeInt(bytes.length);
            }
        }

        // Resume at the last complete line. Replaying after an interrupted index update is idempotent.
        private void catchUp() throws IOException {
            if (!Files.exists(log)) return;
            Files.createDirectories(index);
            Path cursor = index.resolve("cursor");
            int first = 0;
            long start = 0;
            if (Files.exists(cursor)) {
                try (var input = new DataInputStream(Files.newInputStream(cursor))) {
                    first = input.readInt();
                    start = input.readLong();
                } catch (EOFException truncated) { first = 0; start = 0; }
            }
            int last = last(log);
            long initial = start;
            for (int number = first; number <= last; number++) {
                Path path = segment(log, number);
                if (number != first) start = 0;
                long length;
                synchronized (AuditFiles.class) { length = Files.size(path); }
                if (start >= length) continue;
                try (var input = new BufferedInputStream(Files.newInputStream(path))) {
                    input.skipNBytes(start);
                    var line = new ByteArrayOutputStream();
                    for (long pos = start; pos < length; pos++) {
                        if ((pos & 8191) == 0 && Thread.currentThread().isInterrupted())
                            throw new InterruptedIOException("History reader stopped");
                        int b = input.read();
                        if (b == -1) throw new EOFException(path.toString());
                        if (b == '\n') {
                            record(number, start, line.toByteArray());
                            line.reset();
                            start = pos + 1;
                        } else line.write(b);
                    }
                    if (line.size() > 0) record(number, start, line.toByteArray());
                }
            }
            if (first == last && initial == start) return;
            Path tmp = index.resolve("cursor.tmp");
            try (var out = new DataOutputStream(Files.newOutputStream(tmp))) {
                out.writeInt(last);
                out.writeLong(start);
            }
            replace(tmp, cursor);
        }

        synchronized ItemLedger.EventPage page(String uid, int page, int size) {
            var result = new ArrayList<ItemMovementEvent>();
            try {
                Path path = offsets(uid);
                catchUp();
                if (!Files.exists(path)) return new ItemLedger.EventPage(List.of(), 0);
                try (var offsets = new RandomAccessFile(path.toFile(), "r")) {
                    int total = (int) Math.min(Integer.MAX_VALUE, offsets.length() / WIDTH);
                    long end = total - (long) (page - 1) * size;
                    for (long i = end - 1; i >= 0 && result.size() < size; i--) {
                        offsets.seek(i * WIDTH);
                        Path source = segment(log, offsets.readInt());
                        long pos = offsets.readLong();
                        int length = offsets.readInt();
                        try (var file = new RandomAccessFile(source.toFile(), "r")) {
                            if (length < 0 || length > file.length() - pos) throw new IOException("Invalid index");
                            byte[] line = new byte[length];
                            file.seek(pos);
                            file.readFully(line);
                            var event = JSON.fromJson(new String(line, StandardCharsets.UTF_8), ItemMovementEvent.class);
                            if (!uid.equals(event.uid())) throw new IOException("Stale history index for " + source);
                            result.add(event);
                        }
                    }
                    return new ItemLedger.EventPage(List.copyOf(result), total);
                }
            } catch (IllegalArgumentException invalidUid) {
                return new ItemLedger.EventPage(List.of(), 0);
            } catch (IOException e) { throw new UncheckedIOException(e); }
        }
    }
}
