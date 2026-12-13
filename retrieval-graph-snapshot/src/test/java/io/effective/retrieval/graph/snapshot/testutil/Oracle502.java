package io.effective.retrieval.graph.snapshot.testutil;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Feature 502 (T002): the merge-base content oracle for the gzip level change.
 *
 * <p>The oracle file holds, for one deterministic fixture file written by the MERGE-BASE build (gzip level 6):
 * the member count, the sha256 and length of each inflated member, and the sha256 of the whole compressed
 * file. It was captured with {@code -Dgz502.capture=true} before any production change (commit order in
 * {@code specs/502-index-serial-waste/tasks.md}, T002). Inflated digests must stay equal after the change
 * (FR-005); the compressed digest must not (FR-004).
 *
 * <p><b>Regenerating.</b> The inflated digests pin the fixture's serialized CONTENT, so a later change to the
 * snapshot or fact-cache schema legitimately changes them. Then re-capture with
 * {@code -Dgz502.capture=true} on the build that changes the schema, and say so in that feature. The
 * compressed {@code file.sha256} is provenance for the capture JVM's zlib and is never asserted. Capture
 * describes {@link GzipMembers#mergeBaseWrite} of the saved file, so a capture on a post-502 build still
 * records the merge-base writer's digest, not the level-3 save's.
 */
public final class Oracle502 {

    public static final String CAPTURE_PROPERTY = "gz502.capture";

    private Oracle502() {
    }

    /** The fixture the snapshot oracle was captured over: seeded, so identical in every JVM. */
    public static GraphSnapshot snapshotFixture() {
        return MigrationFixtures.largeRandomSnapshot(2_000, 6_000, 502L);
    }

    public static boolean capturing() {
        return Boolean.getBoolean(CAPTURE_PROPERTY);
    }

    /** The oracle entries describing {@code gzipFile}'s bytes. */
    public static Map<String, String> describe(byte[] gzipFile) {
        Map<String, String> entries = new TreeMap<>();
        List<byte[]> members = GzipMembers.split(gzipFile);
        entries.put("members", Integer.toString(members.size()));
        for (int i = 0; i < members.size(); i++) {
            byte[] raw = GzipMembers.inflate(members.get(i));
            entries.put("member." + i + ".inflated.length", Integer.toString(raw.length));
            entries.put("member." + i + ".inflated.sha256", GzipMembers.sha256(raw));
        }
        entries.put("file.sha256", GzipMembers.sha256(gzipFile));
        return entries;
    }

    /** Writes the oracle into the module's test resources (capture mode only; cwd is the module dir). */
    public static void write(String resource, Map<String, String> entries) {
        StringBuilder text = new StringBuilder("# Feature 502 merge-base gzip oracle (T002). Inflated digests = merge-base content; "
                + "re-capture only on a schema change (see Oracle502). file.sha256 = capture-JVM provenance.\n");
        entries.forEach((k, v) -> text.append(k).append('=').append(v).append('\n'));
        Path target = Path.of("src/test/resources").resolve(resource.substring(1));
        try {
            Files.createDirectories(target.getParent());
            Files.writeString(target, text, StandardCharsets.UTF_8);
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    /** Reads a committed oracle from the classpath. */
    public static Map<String, String> read(Class<?> anchor, String resource) {
        Map<String, String> entries = new TreeMap<>();
        try (InputStream in = anchor.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IllegalStateException("missing oracle resource " + resource
                        + " (capture it on the merge base with -D" + CAPTURE_PROPERTY + "=true)");
            }
            for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
                if (line.isBlank() || line.startsWith("#")) {
                    continue;
                }
                int eq = line.indexOf('=');
                entries.put(line.substring(0, eq), line.substring(eq + 1));
            }
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
        return entries;
    }

    /** The oracle with the compressed-file digest removed: the part that must survive the level change. */
    public static Map<String, String> content(Map<String, String> entries) {
        Map<String, String> copy = new TreeMap<>(entries);
        copy.remove("file.sha256");
        return copy;
    }
}
