package io.effective.retrieval.core.runtime.index.receipts;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.plugin.skip.SkipCategory;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/**
 * Feature 533 (T023, FR-014, FR-014a, contracts/receipts.md). The project root here does not exist: a lookup that
 * touched the filesystem for the looked-up path could not answer, and the reader counts every read it is allowed.
 */
class SkipReceiptQueryTest {

    private static final Path ROOT = Path.of("/no/such/project/root");
    private static final String SHA = "a".repeat(64);

    private static ReceiptSet set() {
        TreeMap<String, ReceiptSet.InventoryRow> inventory = new TreeMap<>();
        inventory.put("src/Made.java", row(List.of("java"), List.of("java")));
        inventory.put("src/Both.java", row(List.of("java"), List.of("java", "jpa")));
        inventory.put("src/Empty.java", row(List.of(), List.of("java")));
        inventory.put("notes.txt", row(List.of(), List.of()));
        List<SkipReceipt> receipts = List.of(
                new SkipReceipt("jpa", "src/Both.java", "jpa.parse_failure", SkipCategory.PARSE_FAILED, Map.of("l", 3)),
                new SkipReceipt("java", "src/Both.java", "java.read_failure", SkipCategory.UNREADABLE, Map.of()),
                new SkipReceipt("java", "src/Big.java", "java.parse.file-too-large", SkipCategory.TOO_LARGE,
                        Map.of("bytes", 9)),
                new SkipReceipt("jpa", "src/Big.java", "jpa.odd", SkipCategory.OTHER, Map.of()));
        return new ReceiptSet(new TreeSet<>(), inventory, receipts,
                Map.of("java", Map.of(SkipCategory.PARSE_FAILED, 2L)));
    }

    private static ReceiptSet.InventoryRow row(List<String> produced, List<String> matched) {
        return new ReceiptSet.InventoryRow(new TreeSet<>(produced), new TreeSet<>(matched));
    }

    private static ReceiptSet withUndetermined() {
        ReceiptSet base = set();
        return new ReceiptSet(new TreeSet<>(List.of("legacy")), base.inventory(),
                base.receipts(), base.unattributedByPlugin());
    }

    /** A reader over {@code set}, counting reads. */
    private static class Counting implements SkipReceiptQuery.Reader {
        final ReceiptSet set;
        final ReceiptSummary summary;
        final boolean exists;
        final AtomicInteger sidecarReads = new AtomicInteger();

        Counting(ReceiptSet set, ReceiptSummary summary, boolean exists) {
            this.set = set;
            this.summary = summary;
            this.exists = exists;
        }

        Counting(ReceiptSet set) {
            this(set, ReceiptSummary.of(set, SHA), true);
        }

        @Override
        public Optional<SkipReceiptQuery.Generation> generation() {
            return Optional.of(new SkipReceiptQuery.Generation("generation-7", summary));
        }

        @Override
        public boolean sidecarExists() {
            return exists;
        }

        @Override
        public Optional<ReceiptSet> sidecar(String sha256) {
            sidecarReads.incrementAndGet();
            return exists && sha256.equals(SHA) ? Optional.ofNullable(set) : Optional.empty();
        }
    }

    private static Map<String, Object> lookup(SkipReceiptQuery.Reader reader, String path) {
        return SkipReceiptQuery.query(ROOT, SkipReceiptQuery.Request.lookup(path), reader);
    }

    @Test
    void everyOutcomeIsReportedPerPluginInIdOrder() {
        Counting reader = new Counting(withUndetermined());
        assertThat(lookup(reader, "src/Made.java")).isEqualTo(Map.of("status", "IN_SCOPE", "path", "src/Made.java",
                "outcomes", List.of(Map.of("plugin", "java", "outcome", "PRODUCED"),
                        Map.of("plugin", "legacy", "outcome", "MATCH_UNKNOWN"))));
        assertThat(lookup(reader, "./src/../src/Both.java")).isEqualTo(Map.of("status", "IN_SCOPE",
                "path", "src/Both.java", "outcomes", List.of(
                        Map.of("plugin", "java", "outcome", "PRODUCED", "receipts", List.of(
                                Map.of("code", "java.read_failure", "category", "unreadable", "details", Map.of()))),
                        Map.of("plugin", "jpa", "outcome", "SKIPPED", "receipts", List.of(
                                Map.of("code", "jpa.parse_failure", "category", "parse_failed",
                                        "details", Map.of("l", 3)))),
                        Map.of("plugin", "legacy", "outcome", "MATCH_UNKNOWN"))));
        assertThat(lookup(reader, "src/Empty.java")).extracting(m -> m.get("outcomes")).isEqualTo(List.of(
                Map.of("plugin", "java", "outcome", "PROCESSED_EMPTY"),
                Map.of("plugin", "legacy", "outcome", "MATCH_UNKNOWN")));
        assertThat(lookup(reader, ROOT.resolve("src/Big.java").toString())).as("absolute inside the root")
                .extracting(m -> m.get("path")).isEqualTo("src/Big.java");
        assertThat(reader.sidecarReads).hasValue(4);
    }

    @Test
    void aPathNotWalkedOrWalkedButUnclaimedIsNotInScope() {
        Counting reader = new Counting(set());
        assertThat(lookup(reader, "src/Never.java")).isEqualTo(Map.of("status", "NOT_IN_SCOPE"));
        assertThat(lookup(reader, "notes.txt")).as("walked, no plugin claims it").isEqualTo(
                Map.of("status", "NOT_IN_SCOPE"));
        assertThat(lookup(new Counting(withUndetermined()), "notes.txt")).as("an undetermined domain may claim it")
                .extracting(m -> m.get("status")).isEqualTo("IN_SCOPE");
    }

    @Test
    void aPathOutsideTheRootIsRefusedBeforeAnythingIsRead() {
        Counting reader = new Counting(set());
        for (String path : List.of("../outside.java", "src/../../outside.java", "/etc/passwd",
                ROOT.getParent().resolve("sibling/A.java").toString(), "", ".")) {
            assertThat(lookup(reader, path)).as(path)
                    .containsEntry("error", "index.receipt_path_outside_root").containsKey("message");
        }
        assertThat(reader.sidecarReads).hasValue(0);
    }

    @Test
    void everyUnavailableReasonIsNamed() {
        ReceiptSet set = set();
        SkipReceiptQuery.Reader notIndexed = new Counting(set) {
            @Override
            public Optional<SkipReceiptQuery.Generation> generation() {
                return Optional.empty();
            }
        };
        Map<String, SkipReceiptQuery.Reader> readers = new TreeMap<>(Map.of(
                "not_indexed", notIndexed,
                "pre_feature", new Counting(set, null, true),
                "carry_forward_unavailable", new Counting(set,
                        ReceiptSummary.unavailable(ReceiptSummary.CARRY_FORWARD_UNAVAILABLE), true),
                "sidecar_missing", new Counting(set, ReceiptSummary.of(set, SHA), false),
                "digest_mismatch", new Counting(set, ReceiptSummary.of(set, "b".repeat(64)), true)));
        readers.forEach((reason, reader) -> {
            Map<String, Object> expected = Map.of("status", "RECEIPTS_UNAVAILABLE", "reason", reason);
            assertThat(lookup(reader, "src/Made.java")).as(reason + " lookup").isEqualTo(expected);
            assertThat(SkipReceiptQuery.query(ROOT, SkipReceiptQuery.Request.listing(), reader))
                    .as(reason + " listing").isEqualTo(expected);
        });
    }

    @Test
    void theListingPagesWithTheSameTotalsAndConcatenatesToTheSet() {
        Counting reader = new Counting(set());
        List<Object> all = new ArrayList<>();
        Object totals = null;
        String cursor = null;
        int pages = 0;
        do {
            Map<String, Object> page = SkipReceiptQuery.query(ROOT,
                    new SkipReceiptQuery.Request(null, null, null, cursor, 1), reader);
            assertThat(page).containsEntry("status", "OK").containsEntry("generationId", "generation-7")
                    .containsEntry("filteredCount", 4);
            if (totals == null) {
                totals = page.get("totals");
            }
            assertThat(page.get("totals")).as("identical on every page").isEqualTo(totals);
            all.addAll((List<?>) page.get("receipts"));
            cursor = (String) page.get("nextCursor");
            pages++;
        } while (cursor != null);
        assertThat(pages).isEqualTo(4);
        assertThat(all).extracting(item -> ((Map<?, ?>) item).get("path") + "|" + ((Map<?, ?>) item).get("plugin")
                + "|" + ((Map<?, ?>) item).get("code")).containsExactly(
                        "src/Big.java|java|java.parse.file-too-large", "src/Big.java|jpa|jpa.odd",
                        "src/Both.java|java|java.read_failure", "src/Both.java|jpa|jpa.parse_failure");
        assertThat(totals).isEqualTo(Map.of("rowCount", 4, "distinctFileCount", 2,
                "rowsByCategory", Map.of("too_large", 1, "parse_failed", 1, "unreadable", 1, "other", 1),
                "rowsByPlugin", Map.of("java", 2, "jpa", 2),
                "unattributedByCategory", Map.of("too_large", 0, "parse_failed", 2, "unreadable", 0, "other", 0)));
    }

    @Test
    void filtersNarrowTheRowsButNotTheTotals() {
        Counting reader = new Counting(set());
        Map<String, Object> all = SkipReceiptQuery.query(ROOT, SkipReceiptQuery.Request.listing(), reader);
        Map<String, Object> jpa = SkipReceiptQuery.query(ROOT,
                new SkipReceiptQuery.Request(null, null, "jpa", null, null), reader);
        Map<String, Object> parse = SkipReceiptQuery.query(ROOT,
                new SkipReceiptQuery.Request(null, "parse_failed", "jpa", null, null), reader);
        assertThat(all).containsEntry("filteredCount", 4).doesNotContainKey("nextCursor");
        assertThat(jpa).containsEntry("filteredCount", 2).containsEntry("totals", all.get("totals"));
        assertThat(parse).containsEntry("filteredCount", 1).containsEntry("totals", all.get("totals"));
        assertThat((List<?>) parse.get("receipts")).singleElement()
                .isEqualTo(Map.of("path", "src/Both.java", "plugin", "jpa", "code", "jpa.parse_failure",
                        "category", "parse_failed", "details", Map.of("l", 3)));
    }

    @Test
    void boundsCursorsAndConflictsAreCodedRefusals() {
        Counting reader = new Counting(set());
        String conflict = "index.receipt_arguments_conflict";
        for (SkipReceiptQuery.Request request : List.of(
                new SkipReceiptQuery.Request("src/Made.java", "too_large", null, null, null),
                new SkipReceiptQuery.Request("src/Made.java", null, "java", null, null),
                new SkipReceiptQuery.Request("src/Made.java", null, null, "x", null),
                new SkipReceiptQuery.Request("src/Made.java", null, null, null, 5),
                new SkipReceiptQuery.Request(null, "huge", null, null, null),
                new SkipReceiptQuery.Request(null, null, null, null, 0),
                new SkipReceiptQuery.Request(null, null, null, null, 501))) {
            assertThat(SkipReceiptQuery.query(ROOT, request, reader)).as(request.toString())
                    .containsEntry("error", conflict);
        }
        assertThat(SkipReceiptQuery.query(ROOT, new SkipReceiptQuery.Request(null, null, null, null, 500), reader))
                .containsEntry("status", "OK");
        String stale = token(1, "b".repeat(64), null);
        for (String cursor : List.of(stale, "!!not-base64!!", token(99, SHA, null))) {
            assertThat(SkipReceiptQuery.query(ROOT, new SkipReceiptQuery.Request(null, null, null, cursor, null),
                    reader)).as(cursor).containsEntry("error", "index.receipt_cursor_stale");
        }
    }

    @Test
    void onlyAnExplicitNegativeCanRemoveAnUnknown() {
        ReceiptSet old = withUndetermined();
        for (String name : List.of("X.JAVA", "X.java.bak", "src.java/X", "文档", "λ.java")) {
            old.inventory().put(name, ReceiptSet.InventoryRow.EMPTY);
        }
        ReceiptSet current = new ReceiptSet(old.undeterminedDomainPlugins(), old.inventory(),
                old.receipts(), old.unattributedByPlugin(), Map.of(), Map.of("legacy", java.util.Set.of(".java")));
        Counting reader = new Counting(current);
        for (String path : List.of("notes.txt", "X.JAVA", "X.java.bak", "src.java/X", "文档")) {
            assertThat(lookup(new Counting(old), path)).as(path).containsEntry("status", "IN_SCOPE");
            assertThat(lookup(reader, path)).as(path).isEqualTo(Map.of("status", "NOT_IN_SCOPE"));
        }
        for (String path : List.of("src/Made.java", "src/Empty.java", "src/Both.java", "λ.java")) {
            assertThat(lookup(reader, path)).as(path).isEqualTo(lookup(new Counting(old), path));
        }
        assertThat(lookup(reader, "src\\Both.java")).isEqualTo(lookup(reader, "src/Both.java"));
        assertThat(lookup(reader, "λ.java")).containsEntry("outcomes",
                List.of(Map.of("plugin", "legacy", "outcome", "MATCH_UNKNOWN")));
    }

    @Test
    void positiveFactsWinEvenWhenADeclarationContradictsThem() {
        ReceiptSet base = set();
        var plugins = new TreeSet<>(List.of("java", "jpa"));
        var incompatible = java.util.Set.of(".xml");
        var current = new ReceiptSet(plugins, base.inventory(), base.receipts(), base.unattributedByPlugin(),
                Map.of(), Map.of("java", incompatible, "jpa", incompatible));
        for (String path : base.inventory().keySet()) {
            assertThat(lookup(new Counting(current), path)).as(path).isEqualTo(lookup(new Counting(base), path));
        }
        assertThat(current.skippedFileCountByPlugin()).isEqualTo(base.skippedFileCountByPlugin());
    }

    private static String token(int offset, String sha256, String plugin) {
        return SkipReceiptQuery.encodeCursor(offset, ROOT, "generation-7", sha256, null, plugin);
    }

    private static Map<String, Object> page(Counting reader, String reason, String plugin, String cursor, int size) {
        return SkipReceiptQuery.query(ROOT, new SkipReceiptQuery.Request(null, reason, plugin, cursor, size), reader);
    }

    @Test
    void continuationIsBoundToTheFilterEvenWhenResultSizesCoincide() {
        var reader = new Counting(set());
        var first = page(reader, null, "java", null, 1);
        var cursor = (String) first.get("nextCursor");
        assertThat(first).containsEntry("filteredCount", 2);
        assertThat(cursor).isNotBlank();
        String stale = "index.receipt_cursor_stale";
        assertThat(page(reader, null, "jpa", cursor, 1)).containsEntry("error", stale);
        assertThat(page(reader, null, null, cursor, 1)).containsEntry("error", stale);
        var all = page(reader, null, null, null, 1);
        var fromAll = (String) all.get("nextCursor");
        assertThat(page(reader, null, "java", fromAll, 1)).containsEntry("error", stale);
        assertThat(page(reader, "too_large", null, fromAll, 1)).containsEntry("error", stale);
        assertThat(fromAll).isNotEqualTo(cursor);
        var second = page(reader, null, "java", cursor, 500);
        assertThat(second).containsEntry("totals", all.get("totals")).doesNotContainKey("nextCursor");
        assertThat(second.get("receipts")).isEqualTo(List.of(Map.of("path", "src/Both.java", "plugin", "java",
                "code", "java.read_failure", "category", "unreadable", "details", Map.of())));
    }

    @Test
    void categoryPresenceAndValueSurvivePaginationWithAUnicodePlugin() {
        String plugin = "a:λ.b";
        List<SkipReceipt> rows = new ArrayList<>();
        for (String name : List.of("1", "2", "3")) {
            for (var category : List.of(SkipCategory.OTHER, SkipCategory.TOO_LARGE)) {
                rows.add(new SkipReceipt(plugin, name, "code." + category.wire(), category, Map.of()));
            }
        }
        var reader = new Counting(new ReceiptSet(new TreeSet<>(), new TreeMap<>(), rows, Map.of()));
        var subset = page(reader, "other", plugin, null, 3);
        var first = page(reader, "other", plugin, null, 1);
        String cursor = (String) first.get("nextCursor");
        assertThat(cursor).isNotBlank();
        assertThat(subset).containsEntry("filteredCount", 3);
        for (var rejected : List.of(page(reader, "too_large", plugin, cursor, 1),
                page(reader, null, plugin, cursor, 1), page(reader, "other", null, cursor, 1))) {
            assertThat(rejected).containsEntry("error", "index.receipt_cursor_stale").doesNotContainKey("receipts");
        }
        var next = page(reader, "other", plugin, cursor, 2);
        assertThat(next).doesNotContainKey("nextCursor").containsEntry("totals", first.get("totals"));
        List<Object> actual = new ArrayList<>((List<?>) first.get("receipts"));
        actual.addAll((List<?>) next.get("receipts"));
        assertThat(actual).isEqualTo(subset.get("receipts"));
    }

    @Test
    void rejectLegacyEditedInRangeNonCanonicalAndOversizedTokens() {
        var reader = new Counting(set());
        var encoder = java.util.Base64.getUrlEncoder().withoutPadding();
        var current = (String) page(reader, null, null, null, 1).get("nextCursor");
        byte[] raw = java.util.Base64.getUrlDecoder().decode(current);
        java.nio.ByteBuffer.wrap(raw).putInt(1, 2);
        String edited = encoder.encodeToString(raw);
        var old = encoder.encodeToString(("1:" + SHA).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        for (int offset : List.of(-1, 0, 4, Integer.MIN_VALUE, Integer.MAX_VALUE)) {
            var token = token(offset, SHA, null);
            assertThat(page(reader, null, null, token, 1)).as("offset %d", offset)
                    .containsEntry("error", "index.receipt_cursor_stale");
        }
        assertThat(current).isNotEqualTo(token(1, SHA, ""));
        assertThat(current).isNotEqualTo(token(1, SHA, "null"));
        assertThat(edited).isNotEqualTo(current);
        for (String bad : List.of(old, edited, current + "==", "x".repeat(5000), "", "0")) {
            assertThat(page(reader, null, null, bad, 1)).containsEntry("error", "index.receipt_cursor_stale");
        }
    }

    @Test
    void identicalBytesStillRequireTheOriginalProjectAndGeneration() {
        var reader = new Counting(set());
        var first = page(reader, null, null, null, 1);
        String cursor = (String) first.get("nextCursor");
        var next = new SkipReceiptQuery.Request(null, null, null, cursor, 3);
        var canonical = SkipReceiptQuery.query(ROOT.resolve("nested/.."), next, reader);
        assertThat(canonical).containsEntry("status", "OK").doesNotContainKey("nextCursor");
        assertThat(canonical).isEqualTo(SkipReceiptQuery.query(ROOT, next, reader));
        assertThat(SkipReceiptQuery.query(ROOT.resolveSibling("other"), next, reader))
                .containsEntry("error", "index.receipt_cursor_stale");
        Counting rebuilt = new Counting(set()) {
            @Override
            public Optional<SkipReceiptQuery.Generation> generation() {
                return Optional.of(new SkipReceiptQuery.Generation("generation-8", summary));
            }
        };
        assertThat(SkipReceiptQuery.query(ROOT, next, rebuilt)).containsEntry("error", "index.receipt_cursor_stale");
        assertThat(page(rebuilt, null, null, null, 1)).containsEntry("generationId", "generation-8")
                .containsEntry("receipts", first.get("receipts")).doesNotContainEntry("nextCursor", cursor);
    }
}
