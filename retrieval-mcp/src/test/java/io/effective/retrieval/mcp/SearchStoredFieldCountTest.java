package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.parallel.Isolated;

/**
 * Feature 452 (SCH-04, FR-006): the exact number of Lucene stored-document loads ONE warm served search and
 * assemble make on the 50-class corpus, and how many come from {@code probeMatches}. The pin counts LOADS, not
 * their width: narrowing the fields a load reads leaves it unchanged (mutation M3), loading fewer documents moves
 * it. A change to what a search loads must update it deliberately. Values: {@code evidence/count-pin.txt}.
 *
 * <p><b>Updated by feature 497.</b> 452 found the probe's superset query was the lever (161 of 167 and 200 of 205
 * loads, nearly all discarded). 497 made the domain-core wildcards one conjunction, so a name holding only some of
 * the query's tokens is no longer a candidate. Search: 167 → 53 loads, 161 → 47 at the probe: 44 real matches (C1 and
 * C10–C19, four artifacts each) plus C21, C31 and C41, whose names hold both {@code c} and {@code 1} and so pass
 * the conjunction before the predicate rejects them (their core is {@code [c, 21]}). Assemble ({@code change C1 m}: no name holds all of change, c1 and m): 205 → 5, 200 →
 * 0 at the probe. The "probe dominates" assertion described the defect, so it was replaced by the exact pins.
 */
@Isolated("JFR method tracing is JVM-wide; the thread filter is the attribution, isolation keeps it quiet")
class SearchStoredFieldCountTest {

    private static final String PROBE = "LuceneArtifactSearch.probeMatches";

    @TempDir
    static Path dir;

    private static McpToolGateway gateway;

    @BeforeAll
    static void index() throws Exception {
        Path root = dir.resolve("corpus");
        ServingVerificationHarness.corpus(root, 50);
        gateway = ServingVerificationHarness.indexedGateway(root);
        for (int i = 0; i < 5; i++) {
            ServingVerificationHarness.call(gateway, "search_artifacts", "{\"query\":\"C1\"}");
            ServingVerificationHarness.call(gateway, "assemble_related_context", "{\"prompt\":\"change C1 m\"}");
        }
    }

    @Test
    void aWarmSearchLoadsExactlyThePinnedStoredDocuments() throws Exception {
        assertPinned("search_artifacts", "{\"query\":\"C1\"}", 53, 47);
    }

    @Test
    void aWarmAssembleLoadsExactlyThePinnedStoredDocuments() throws Exception {
        assertPinned("assemble_related_context", "{\"prompt\":\"change C1 m\"}", 5, 0);
    }

    private static void assertPinned(String tool, String args, long total, long probe) throws Exception {
        SearchStoredFieldTrace.Trace trace = SearchStoredFieldTrace.trace(dir, 1,
                () -> ServingVerificationHarness.call(gateway, tool, args));
        System.out.println("SEARCH-STORED-PIN " + tool + " loads=" + trace.loads() + " bySite=" + trace.bySite()
                + " byDescriptor=" + trace.byDescriptor());
        assertThat(trace.byDescriptor().keySet()).as("only the two final overloads fire")
                .isSubsetOf(SearchStoredFieldTrace.LEGAL_DESCRIPTORS);
        assertThat(trace.loads()).as(tool + " stored-document loads").isEqualTo(total);
        assertThat(trace.bySite().getOrDefault(PROBE, 0L)).as(tool + " loads at probeMatches").isEqualTo(probe);
    }
}
