package ru.fedukhin.edt.mcp.tools.testrun.internal;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.StringReader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import ru.fedukhin.edt.mcp.tools.eventlog.internal.EventRecord;
import ru.fedukhin.edt.mcp.tools.eventlog.internal.LgfParser;
import ru.fedukhin.edt.mcp.tools.eventlog.internal.LgpParser;

/** Числовой адрес начала сеанса. Платформа повторно использует номер после его окончания. */
public record ObservedSession(Path partition, long fromOffset, long number, long date,
        long connection, int computer, int application, int user) {

    boolean startsAt(EventRecord record) {
        return SessionErrorProbe.SESSION_START.equals(record.event) && record.session == number
            && record.dateRaw == date && record.connectionId == connection && record.computerSeq == computer
            && record.applicationSeq == application && record.userSeq == user;
    }

    boolean finishesAt(EventRecord record) {
        return "_$Session$_.Finish".equals(record.event) && record.session == number && record.connectionId == connection;
    }

    /** Ищем Finish строго после прочитанного Start и до повторного использования этого номера. */
    public boolean finishConfirmed() throws IOException {
        if (!Files.isRegularFile(partition)) return false;
        Path directory = partition.getParent();
        var parser = new LgpParser(new LgfParser().parse(directory.resolve("1Cv8.lgf")));
        class Scan {
            boolean started, finished, reused;
            boolean accept(EventRecord record) {
                if (record.session != number) return true;
                if (SessionErrorProbe.SESSION_START.equals(record.event)) {
                    if (started) reused = true;
                    else started = startsAt(record);
                } else if (started && finishesAt(record)) {
                    finished = true;
                }
                return !finished && !reused && !Thread.currentThread().isInterrupted();
            }
        }
        var scan = new Scan();
        int remainingBytes = 4 * 1024 * 1024;
        try (var files = Files.list(directory)) {
            var partitions = files.filter(p -> p.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".lgp"))
                .filter(p -> p.compareTo(partition) >= 0).sorted().iterator();
            while (partitions.hasNext() && !Thread.currentThread().isInterrupted()) {
                Path part = partitions.next();
                long offset = part.equals(partition) ? fromOffset : 0;
                var chunk = SessionErrorProbe.readAppended(part, offset, remainingBytes);
                remainingBytes -= chunk.bytesRead();
                if (chunk.text() != null) {
                    var outcome = parser.stream(new BufferedReader(new StringReader(chunk.text())), null, scan::accept);
                    if (scan.finished || scan.reused) return scan.finished;
                    if (outcome.partial()) return false;
                }
                if (!chunk.complete() || remainingBytes == 0) return false;
            }
            return false;
        }
    }
}
