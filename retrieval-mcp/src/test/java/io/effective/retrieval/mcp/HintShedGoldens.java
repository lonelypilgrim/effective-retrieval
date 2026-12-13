package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Feature 394 (T002) — the ONE definition of every pre-change golden case, shared by the capture
 * {@link #main} and by {@link HintShedNoOpTest}.
 *
 * <p>The point of the shared definition is that a golden and the assertion that reads it cannot
 * drift: a case is a name, a bound and a page supplier, and both sides build the page from the same
 * supplier. A golden file whose cases were described twice would let a fixture change silently turn
 * an identity assertion into a comparison of two different pages.
 *
 * <p>The goldens are the bytes the truncator produced at the PRE-FEATURE head. Capture with:
 *
 * <pre>
 *   ./mvnw -o -q -pl retrieval-mcp -Djacoco.skip=true test-compile
 *   java -cp "$(cat retrieval-mcp/target/test-classpath.txt)" \
 *        io.effective.retrieval.mcp.HintShedGoldens retrieval-mcp/src/test/resources/394/head-goldens.tsv
 * </pre>
 *
 * <p>Two kinds of row live in the file and they make opposite claims:
 * <ul>
 *   <li><b>identity</b> rows — the five silent C6 cases, the bound sweep, the two 100x800 shapes and
 *       the traverse shape. These must be byte-identical after the feature, and are the
 *       characterization suite: green before, green after.</li>
 *   <li><b>unshed</b> rows — the three shapes the feature CHANGES, recorded as the shipped truncator
 *       served them. Nothing asserts identity on these; they exist so a recovery test can state
 *       which branch the pre-feature code took at that exact fixture without adding a production
 *       seam to ask it.</li>
 * </ul>
 */
final class HintShedGoldens {

    static final String RESOURCE = "/394/head-goldens.tsv";
    static final int SEARCH_BOUND = 65_536;

    /** A named page under a named bound. The supplier is called fresh every time: pages are mutable. */
    record Case(String name, String kind, int bound, Supplier<Map<String, Object>> page) {
        static final String IDENTITY = "identity";
        static final String UNSHED = "unshed";
    }

    /** What the truncator did with a case: enough to fail a test with a readable message. */
    record Observation(String name, String kind, int bytes, int rows, String reason, String sha256) {
        String toRow() {
            return String.join("\t", name, kind, String.valueOf(bytes), String.valueOf(rows), reason, sha256);
        }

        static Observation fromRow(String row) {
            String[] f = row.split("\t", -1);
            if (f.length != 6) {
                throw new IllegalArgumentException("golden row must have 6 fields: " + row);
            }
            return new Observation(f[0], f[1], Integer.parseInt(f[2]), Integer.parseInt(f[3]), f[4], f[5]);
        }
    }

    private HintShedGoldens() {
    }

    // ------------------------------------------------------------------ the cases

    static List<Case> cases() {
        List<Case> cases = new ArrayList<>();

        // (a) the five silent C6 cases — the shed must not fire on any of them.
        cases.add(identity("c6-rows-too-large-after-shed", SEARCH_BOUND,
                () -> RowCarryingPages.search(3, 70_000, "h".repeat(70_000))));
        cases.add(identity("c6-hints-absent", SEARCH_BOUND, () -> without(
                RowCarryingPages.searchHeavySummary(5, 40, 70_000), "refinementHints")));
        cases.add(identity("c6-hints-empty", SEARCH_BOUND, () -> withHints(
                RowCarryingPages.searchHeavySummary(5, 40, 70_000), new ArrayList<>())));
        cases.add(identity("c6-hints-not-a-collection", SEARCH_BOUND, () -> withHints(
                RowCarryingPages.search(5, 40, "h".repeat(70_000)), "h".repeat(70_000))));
        cases.add(identity("c6-already-serving-a-row", SEARCH_BOUND,
                () -> RowCarryingPages.search(100, 800, "h".repeat(60_000))));

        // (b) SC-004: the bound sweep on a default-hint page.
        for (int bound : List.of(300, 600, 900, 4_096, 8_192, 16_384, 65_536)) {
            cases.add(identity("sc004-bound-" + bound, bound, () -> RowCarryingPages.search(20, 1_500)));
        }

        // (c) SC-004: the 100x800 shape at a hint that costs nothing and one that costs 96 rows.
        cases.add(identity("sc004-100x800-hint-64", SEARCH_BOUND,
                () -> RowCarryingPages.search(100, 800, "h".repeat(64))));
        cases.add(identity("sc004-100x800-hint-60000", SEARCH_BOUND,
                () -> RowCarryingPages.search(100, 800, "h".repeat(60_000))));

        // (d) the traverse shape, which declares no refinementHints at all.
        cases.add(identity("traverse-shape", SEARCH_BOUND, () -> RowCarryingPages.traverse(50, 800)));

        // (e) the three shapes this feature CHANGES, as the shipped truncator served them.
        cases.add(unshed("unshed-5x40-hint-64420", SEARCH_BOUND,
                () -> RowCarryingPages.search(5, 40, "h".repeat(64_420))));
        cases.add(unshed("unshed-5x40-hint-70000", SEARCH_BOUND,
                () -> RowCarryingPages.search(5, 40, "h".repeat(70_000))));
        cases.add(unshed("unshed-100x800-hint-64500", SEARCH_BOUND,
                () -> RowCarryingPages.search(100, 800, "h".repeat(64_500))));

        assertNamesAreUnique(cases);
        return List.copyOf(cases);
    }

    private static Case identity(String name, int bound, Supplier<Map<String, Object>> page) {
        return new Case(name, Case.IDENTITY, bound, page);
    }

    private static Case unshed(String name, int bound, Supplier<Map<String, Object>> page) {
        return new Case(name, Case.UNSHED, bound, page);
    }

    private static void assertNamesAreUnique(List<Case> cases) {
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        for (Case c : cases) {
            if (!seen.add(c.name())) {
                throw new IllegalStateException("duplicate golden case name: " + c.name());
            }
        }
    }

    private static Map<String, Object> without(Map<String, Object> page, String key) {
        Map<String, Object> copy = new LinkedHashMap<>(page);
        copy.remove(key);
        return copy;
    }

    private static Map<String, Object> withHints(Map<String, Object> page, Object hints) {
        Map<String, Object> copy = new LinkedHashMap<>(page);
        copy.put("refinementHints", hints);
        return copy;
    }

    // ------------------------------------------------------------------ observing

    static Observation observe(Case testCase) {
        Map<String, Object> page = testCase.page().get();
        Object served = new McpResponseTruncator().enforce(
                MaddSeamTestSupport.descriptor("search_artifacts", testCase.bound()), page);
        String json = ResponseJson.toJson(served);
        int rows = 0;
        String reason = "none";
        if (served instanceof Map<?, ?> map) {
            if (map.get("data") instanceof List<?> data) {
                rows = data.size();
            }
            if (map.get("truncation") instanceof McpTruncationMetadata truncation) {
                reason = truncation.reason();
            }
        }
        return new Observation(testCase.name(), testCase.kind(),
                json.getBytes(StandardCharsets.UTF_8).length, rows, reason, sha256(json));
    }

    static Map<String, Observation> load() {
        try (InputStream in = HintShedGoldens.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("missing golden resource " + RESOURCE);
            }
            Map<String, Observation> byName = new LinkedHashMap<>();
            for (String line : new String(in.readAllBytes(), StandardCharsets.UTF_8).split("\n")) {
                String row = line.strip();
                if (row.isEmpty() || row.startsWith("#")) {
                    continue;
                }
                Observation observation = Observation.fromRow(row);
                byName.put(observation.name(), observation);
            }
            return byName;
        } catch (IOException ex) {
            throw new UncheckedIOException(ex);
        }
    }

    private static String sha256(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                out.append(Character.forDigit((b >> 4) & 0xF, 16)).append(Character.forDigit(b & 0xF, 16));
            }
            return out.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is required", ex);
        }
    }

    // ------------------------------------------------------------------ capture

    public static void main(String[] args) throws IOException {
        if (args.length != 1) {
            throw new IllegalArgumentException("usage: HintShedGoldens <output.tsv>");
        }
        // ONE-SHOT. The `unshed` rows record what the truncator did BEFORE the shed existed; re-running
        // this on a tree that carries the feature would rewrite them into post-shed observations and
        // silently turn HintShedRecoveryTest's "the head took branch X here" assertions into
        // tautologies. So: refuse when the shed is present, detected by behaviour rather than by
        // grepping for the constant.
        for (Case unshedCase : cases()) {
            if (!Case.UNSHED.equals(unshedCase.kind())) {
                continue;
            }
            Observation probe = observe(unshedCase);
            if (probe.rows() > 0) {
                throw new IllegalStateException("refusing to recapture: this tree already sheds hints ("
                        + probe.name() + " served " + probe.rows() + " rows, " + probe.reason() + "). The"
                        + " goldens are a capture of the PRE-feature head and are not regenerable from a"
                        + " tree that carries feature 394.");
            }
        }

        List<String> lines = new ArrayList<>();
        lines.add("# Feature 394 (T002) — served bytes at the PRE-FEATURE head. ONE-SHOT: main() refuses");
        lines.add("# to rewrite this file on a tree that sheds hints, so the `unshed` rows stay evidence.");
        lines.add("# name\tkind\tbytes\trows\treason\tsha256(ResponseJson.toJson(served))");
        lines.add("# kind=identity: MUST be unchanged after the feature. kind=unshed: what the shipped");
        lines.add("# truncator did with a shape the feature changes; no identity is claimed on these.");
        for (Case testCase : cases()) {
            lines.add(observe(testCase).toRow());
        }
        Path out = Path.of(args[0]);
        Files.createDirectories(out.getParent());
        Files.writeString(out, String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
        System.out.println("wrote " + (lines.size() - 4) + " golden rows to " + out);
    }
}
