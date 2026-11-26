package runner.api;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

/**
 * One file per HTTP exchange under `runner/logs/e2e-<ts>/`, in the shape the 2026-10-30 probe
 * captures used (removed from the repo on 2026-11-26; see git history): a request block with the
 * full header set and both the plaintext
 * and the on-the-wire body, then the response block with the raw text before any decryption.
 *
 * Files are numbered in send order, so the directory alone reconstructs the chain
 * (`03-gmttime`, `04-obs-temporary-url`, `05-obs-put`, `06-save-record`).
 */
public final class HttpDump {
    private static final DateTimeFormatter STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");
    private static final DateTimeFormatter ISO = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss.SSS");

    private final Path dir;
    private int seq;

    private HttpDump(Path dir) {
        this.dir = dir;
    }

    /** Creates `runner/logs/e2e-<yyyyMMdd-HHmmss>/` and returns the writer for this session. */
    public static HttpDump open(Path logsRoot) {
        String stamp = STAMP.format(LocalDateTime.now());
        Path dir = logsRoot.resolve("e2e-" + stamp);
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot create " + dir, e);
        }
        return new HttpDump(dir);
    }

    /** Appends to an existing session directory (a second subcommand of the same e2e). */
    public static HttpDump reopen(Path dir) {
        try {
            Files.createDirectories(dir);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot create " + dir, e);
        }
        HttpDump dump = new HttpDump(dir);
        try (var entries = Files.list(dir)) {
            dump.seq = (int) entries
                    .filter(p -> p.getFileName().toString().matches("\\d\\d-.*"))
                    .count();
        } catch (IOException e) {
            throw new UncheckedIOException("cannot list " + dir, e);
        }
        return dump;
    }

    public Path dir() {
        return dir;
    }

    /** Writes one exchange. Returns the file it wrote. */
    public Path write(
            String slug,
            String method,
            String url,
            Map<String, String> headers,
            String plaintextBody,
            String wireBody,
            int status,
            long elapsedMillis,
            Map<String, List<String>> responseHeaders,
            String responseBody,
            String decryptedBody) {
        return write(slug, method, url, headers, plaintextBody, wireBody, status, elapsedMillis,
                responseHeaders, responseBody, decryptedBody, null);
    }

    /**
     * Writes one exchange with a note. `note` carries a diagnosis that is neither a header nor a
     * body: the transport error of a request that never left, or the core's account of an answer
     * it could not open. Without it the file would show a sealed body and no reason.
     */
    public Path write(
            String slug,
            String method,
            String url,
            Map<String, String> headers,
            String plaintextBody,
            String wireBody,
            int status,
            long elapsedMillis,
            Map<String, List<String>> responseHeaders,
            String responseBody,
            String decryptedBody,
            String note) {
        seq += 1;
        String name = String.format("%02d-%s.http.txt", seq, slug);
        Path file = dir.resolve(name);
        StringBuilder sb = new StringBuilder(4096);
        sb.append("time=").append(ISO.format(LocalDateTime.now())).append('\n');
        sb.append("== REQUEST ==\n");
        sb.append(method).append(' ').append(url).append("\n\n");
        sb.append("-- headers (full, in send order) --\n");
        for (Map.Entry<String, String> e : headers.entrySet()) {
            sb.append(e.getKey()).append(": ").append(e.getValue()).append('\n');
        }
        sb.append('\n');
        sb.append("-- body plaintext (what the interceptors consume) --\n");
        sb.append(plaintextBody == null ? "<empty>" : plaintextBody).append("\n\n");
        sb.append("-- body on wire (len=")
                .append(wireBody == null ? 0 : utf8Length(wireBody))
                .append(") --\n");
        sb.append(wireBody == null ? "<empty>" : wireBody).append("\n\n");
        sb.append("== RESPONSE ==\n");
        sb.append("status=").append(status).append(" elapsedMs=").append(elapsedMillis).append('\n');
        if (responseHeaders != null) {
            for (Map.Entry<String, List<String>> e : responseHeaders.entrySet()) {
                sb.append(e.getKey()).append(": ").append(String.join(", ", e.getValue())).append('\n');
            }
        }
        sb.append('\n');
        sb.append("-- body raw (len=")
                .append(responseBody == null ? 0 : utf8Length(responseBody))
                .append(") --\n");
        sb.append(responseBody == null ? "<empty>" : responseBody).append("\n\n");
        sb.append("-- body decrypted --\n");
        sb.append(decryptedBody == null ? "<none: raw text is the payload>" : decryptedBody).append('\n');
        if (note != null) {
            sb.append("\n-- note --\n").append(note).append('\n');
        }
        try {
            Files.write(file, sb.toString().getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write " + file, e);
        }
        return file;
    }

    /** Free-form note (a step's decision, a failure that never reached the wire). */
    public void note(String slug, String text) {
        seq += 1;
        Path file = dir.resolve(String.format("%02d-%s.txt", seq, slug));
        try {
            Files.writeString(file, text, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot write " + file, e);
        }
    }

    private static int utf8Length(String value) {
        return value.getBytes(StandardCharsets.UTF_8).length;
    }
}
