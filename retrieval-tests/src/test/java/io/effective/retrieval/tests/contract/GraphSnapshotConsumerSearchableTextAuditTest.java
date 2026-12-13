package io.effective.retrieval.tests.contract;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 054 task T013 (SC-005, FR-012).
 *
 * <p>Static audit: asserts no non-Lucene call site reads
 * {@code artifact.searchableText()} from a graph-derived {@link io.effective.retrieval.core.api.model.Artifact}.
 * After Feature 054 FR-004 dropped {@code searchableText} from the
 * in-memory graph snapshot, any such call returns the empty string and
 * the caller's logic silently breaks. Lucene is the authoritative source
 * for {@code searchableText} on graph-derived consumers; Lucene-direct
 * code paths (via {@code LuceneArtifactSearch.get(id)}) are exempt.
 *
 * <p>Mirrors the {@link CorePluginSettingsBoundaryTest} pattern (037).
 * Allowlist starts empty after Feature 054 lands; any new entry requires
 * an explicit ledger update.
 *
 * <p>LIMITATION: regex-based source scan. A call site that aliases
 * {@code searchableText} via a method reference (e.g.,
 * {@code Artifact::searchableText}) can evade this. Code review remains
 * the backstop.
 */
class GraphSnapshotConsumerSearchableTextAuditTest {

    /**
     * Files explicitly allowed to read {@code Artifact.searchableText}.
     * Empty after Feature 054 — any addition requires a contract-changes
     * ledger entry update.
     */
    private static final List<String> ALLOWLIST = List.of(
            // Lucene index module: it consumes searchableText at index time
            // (it's the authoritative source), so these reads are correct
            // even after Feature 054.
            "retrieval-index-lucene/",
            // Schema and document field-name constants — string references,
            // not value reads.
            "ArtifactSearchDocument.java",
            "LuceneIndexSchema.java",
            // The Artifact record itself defines searchableText (returns it
            // from the accessor) — exempt by definition.
            "retrieval-core-api/src/main/java/io/effective/retrieval/core/api/model/Artifact.java",
            // Feature 347: SearchableText.indexed() reads the STORED text to decide whether it is a
            // deferred flatten (stored == id) and rebuilds it if so. It lives in core-api because the
            // flatten rule is shared, but it has exactly ONE production caller —
            // ArtifactSearchDocument, the Lucene writer — so it reads at index time from the
            // authoritative source, which is precisely what the "retrieval-index-lucene/" exemption
            // above covers. It is emphatically NOT a graph-derived read: on a snapshot-loaded
            // artifact the stored text is empty and indexed() returns empty unchanged (054's
            // sentinel), which SearchableTextTest pins.
            "retrieval-core-api/src/main/java/io/effective/retrieval/core/api/model/SearchableText.java",
            // Tests under retrieval-tests check field-name appearances in
            // contract evidence; they read the schema, not the value.
            "retrieval-tests/src/test/",
            // GraphSnapshotStore writes searchableText to JSON (via
            // searchableDocument())at index time and consumes it (then
            // discards) at load time. Both are bookkeeping, not value-read.
            "GraphSnapshotStore.java",
            // The M-0 measurement test exercises the legacy code path and
            // builds synthetic artifacts that legitimately set searchableText.
            "M0LegacyBaselineMeasurementTest.java",
            // Test that explicitly verifies the drop behavior.
            "GraphSnapshotStoreSearchableTextOmittedTest.java",
            // Write-side indexing-pipeline code: reads searchableText from
            // artifacts BEFORE they are written to the graph snapshot, where
            // the data is still populated (it's only dropped at snapshot
            // construction time per FR-004). These reads are correct.
            "IndexingCoordinator.java",
            // Feature 165: the content-fingerprint helper hashes the served-document fields (incl.
            // searchableText) of the FINAL post-dedup artifacts at index time — the SAME write-side
            // category as IndexingCoordinator/ArtifactConflictResolver. It is invoked from the coordinator
            // on freshly-extracted artifacts BEFORE the graph snapshot drops searchableText (never on a
            // graph-derived artifact), so the read is correct.
            "ArtifactContentFingerprint.java",
            "RoleAssignmentService.java",
            // Feature 122 (T025): the conflict-resolver rebuilds the surviving artifact at dedup time
            // (index-time, BEFORE the graph snapshot drops searchableText), copying searchableText
            // through verbatim — same write-side category as IndexingCoordinator above.
            "ArtifactConflictResolver.java",
            // Feature 499: the cross-file aggregate assembly compares searchableText across one id's per-file
            // contributions (its identity check) inside the coordinator's dedup step — index-time, BEFORE the
            // graph snapshot drops searchableText, on freshly-extracted or fact-cache-reloaded artifacts,
            // never on a graph-derived one. Same write-side category as ArtifactConflictResolver above.
            // Ledger: specs/499-aggregate-record-incremental-exactness/contract-changes.md.
            "CrossFileAggregateAssembly.java",
            // NOTE: RetrievalService.java is intentionally NOT a whole-file
            // allowlist entry (Feature 091a Gate-2 FIX 2). Its single legitimate
            // fallback read inside matchesFilters is exempted by the dedicated,
            // method-scoped guard retrievalServiceSearchableTextReadsAreOnlyInMatchesFilters()
            // below, so any FUTURE .searchableText() read elsewhere in that file
            // still trips this audit.
            // Lucene-direct consumers that resolve searchableText via Lucene,
            // not via graph-derived artifact. These take an Artifact only to
            // pass through to Lucene, not to read .searchableText() directly.
            "retrieval-plugin-",
            "retrieval-cli/",
            "retrieval-distribution/",
            "retrieval-mcp/"
    );

    private static final Pattern READ_PATTERN = Pattern.compile("\\.searchableText\\s*\\(\\s*\\)");

    private static Path projectRoot() {
        Path current = Path.of("").toAbsolutePath().normalize();
        if (current.getFileName() != null && current.getFileName().toString().equals("retrieval-tests")) {
            return current.getParent();
        }
        return current;
    }

    @Test
    void nonLuceneCallSitesDoNotReadSearchableTextFromGraphDerivedArtifact() throws IOException {
        Path repoRoot = projectRoot();
        List<Path> sourceDirs = List.of(
                repoRoot.resolve("retrieval-core-runtime/src/main/java"),
                repoRoot.resolve("retrieval-core-api/src/main/java")
        );

        List<String> violations = new ArrayList<>();
        for (Path sourceDir : sourceDirs) {
            if (!Files.isDirectory(sourceDir)) {
                continue;
            }
            try (var walk = Files.walk(sourceDir)) {
                walk.filter(p -> p.toString().endsWith(".java"))
                        .forEach(file -> {
                            // RetrievalService.java is checked by the dedicated method-scoped
                            // guard below (FIX 2): exclude it here so it is NOT whole-file exempt.
                            if (file.getFileName().toString().equals("RetrievalService.java")) {
                                return;
                            }
                            if (isAllowed(file)) {
                                return;
                            }
                            try {
                                String content = Files.readString(file);
                                if (READ_PATTERN.matcher(content).find()) {
                                    violations.add(file.toString());
                                }
                            } catch (IOException e) {
                                throw new RuntimeException("Failed to read " + file, e);
                            }
                        });
            }
        }

        assertThat(violations)
                .as("Non-Lucene consumers must not read Artifact.searchableText() from a graph-derived "
                        + "artifact (Feature 054 FR-004). Graph-derived artifacts carry empty searchableText; "
                        + "use LuceneArtifactSearch.get(id) instead. If a new consumer is intentional, add it "
                        + "to the ALLOWLIST in this test along with a contract-changes ledger entry.")
                .isEmpty();
    }

    /**
     * Feature 091a Gate-2 FIX 2: narrowed exemption for RetrievalService.java.
     *
     * <p>Rather than whole-file allowlisting RetrievalService.java (which would silently exempt any
     * future {@code .searchableText()} read anywhere in the file), this guard bounds where such a
     * read may appear: the {@code matchesFilters} method body and nowhere else.
     *
     * <p><b>Feature 347 tightened it rather than relaxing it.</b> The guard used to require EXACTLY
     * two reads, both inside {@code matchesFilters}. 347 removed both: the fallback now matches on
     * {@code SearchableText.indexed(artifact)}, because java-source artifacts store their id as
     * {@code searchableText} and a direct read would have degraded that path to id-only matching.
     * So the file now contains ZERO direct reads, and the assertion is the stronger one — none
     * anywhere, and if any is ever reintroduced it must be inside {@code matchesFilters}. The
     * companion assertion checks the fallback still consults the indexed text, so "zero reads" cannot
     * be achieved by quietly dropping the match instead of routing it.
     */
    @Test
    void retrievalServiceSearchableTextReadsAreOnlyInMatchesFilters() throws IOException {
        Path file = projectRoot().resolve(
                "retrieval-core-runtime/src/main/java/io/effective/retrieval/core/runtime/service/RetrievalService.java");
        assertThat(Files.isRegularFile(file)).as("RetrievalService.java must exist").isTrue();
        String content = Files.readString(file);

        // Total reads in the file: the single fallback line reads searchableText twice.
        var matcher = READ_PATTERN.matcher(content);
        List<Integer> readOffsets = new ArrayList<>();
        while (matcher.find()) {
            readOffsets.add(matcher.start());
        }
        assertThat(readOffsets)
                .as("RetrievalService.java must contain NO direct .searchableText() reads since "
                        + "feature 347 routed the fallback through SearchableText.indexed. Any read "
                        + "reintroduced here must live inside matchesFilters, which the loop below "
                        + "enforces for whatever count is found.")
                .isEmpty();

        assertThat(content)
                .as("the fallback must still consult the INDEXED text — otherwise 'zero direct reads' "
                        + "could be satisfied by dropping the token match entirely")
                .contains("SearchableText.indexed(artifact)");

        // Locate the matchesFilters method body by brace matching from its signature.
        int signatureStart = content.indexOf("boolean matchesFilters(");
        assertThat(signatureStart).as("matchesFilters method must be present").isGreaterThanOrEqualTo(0);
        int bodyOpen = content.indexOf('{', signatureStart);
        assertThat(bodyOpen).isGreaterThanOrEqualTo(0);
        int bodyClose = matchingBrace(content, bodyOpen);
        assertThat(bodyClose).as("matchesFilters body must be balanced").isGreaterThan(bodyOpen);

        for (int offset : readOffsets) {
            assertThat(offset)
                    .as(".searchableText() read at offset %d must be inside matchesFilters [%d, %d]",
                            offset, bodyOpen, bodyClose)
                    .isBetween(bodyOpen, bodyClose);
        }
    }

    /** Returns the index of the {@code }} matching the {@code {} at {@code openIndex}. */
    private static int matchingBrace(String content, int openIndex) {
        int depth = 0;
        for (int i = openIndex; i < content.length(); i++) {
            char c = content.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    return i;
                }
            }
        }
        return -1;
    }

    private boolean isAllowed(Path file) {
        String path = file.toString();
        for (String allowed : ALLOWLIST) {
            if (path.contains(allowed)) {
                return true;
            }
        }
        return false;
    }
}
