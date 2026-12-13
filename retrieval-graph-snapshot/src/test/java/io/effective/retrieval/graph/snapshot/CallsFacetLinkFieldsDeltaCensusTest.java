package io.effective.retrieval.graph.snapshot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.testing.Sequential;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Feature 343 (SC-009 / FR-011) — the {@code linkFields} byte delta of the two new keys, measured on the
 * real OpenMRS corpus with feature 342's own census walker.
 *
 * <h2>What is measured, and why it is measured this way</h2>
 *
 * <p>FR-011 forbids an unpublished "negligible" claim: feature 342 measured this column at
 * <b>38,486,776 bytes = 14.60%</b> of a <b>263,661,320-byte</b> snapshot over <b>80,369</b> links, and
 * adding keys to it without a re-census would repeat the "assumed free" error feature 314 refuted for the
 * walk itself.
 *
 * <p>The measurement is a <b>counterfactual on the live snapshot</b>, not a re-index. That is deliberate:
 * re-indexing OpenMRS would move the generation and invalidate the pinned baseline the delta is measured
 * AGAINST, so the two numbers would no longer be comparable — and the 342 census would then fail rather
 * than measure ({@code SnapshotColumnHeapCorpusCensusTest} treats a stale corpus as an error, correctly).
 * Instead this loads the real snapshot, rebuilds it with the two keys added to every {@code calls} link
 * exactly as the mint does, and censuses BOTH. Real link population, real key strings, real map growth.
 *
 * <p>It also computes <b>F-CALLS-FRACTION</b> — how many of the 80,369 links are {@code calls} — which the
 * plan records as uncomputed and without which the delta cannot be read per-{@code calls}-link.
 *
 * <p><strong>Operator-local, never CI.</strong> Tagged {@code measurement}, which this module's Surefire
 * config excludes. Absent corpus ⇒ skip with a reason naming the path, exactly as the 342 census does.
 */
@Sequential
@Tag("measurement")
@DisplayName("343 calls-facet linkFields delta census — OpenMRS corpus (operator-local)")
class CallsFacetLinkFieldsDeltaCensusTest {

    /** Feature 342's published figure for this column, on this corpus. */
    private static final long BASELINE_LINK_FIELDS_BYTES = 38_486_776L;
    private static final long BASELINE_GRAPH_LINK_COUNT = 80_369L;

    private static final String LINK_FIELDS_COLUMN = "linkFields";

    @Test
    @DisplayName("re-census linkFields with and without the two keys, and publish both numbers")
    void censusLinkFieldsDelta() throws IOException {
        Path root = Path.of(System.getProperty("er.openmrs.root",
                System.getProperty("user.home") + "/projects/samples/openmrs-core"));
        Path snapshotPath = root.resolve(".effective-retrieval").resolve("graph-snapshot.json");

        assumeTrue(Files.exists(snapshotPath),
                "343 linkFields delta census SKIPPED: no snapshot at " + snapshotPath
                        + " (operator-local state; set -Der.openmrs.root=<openmrs-core> to point"
                        + " elsewhere). This measurement MUST NOT gate CI.");

        GraphSnapshot loaded = new GraphSnapshotStore().load(snapshotPath);
        assertThat(loaded).isInstanceOf(InMemoryGraphSnapshot.class);
        InMemoryGraphSnapshot before = (InMemoryGraphSnapshot) loaded;

        long linkCount = before.linkCount();
        List<Artifact> artifacts = new ArrayList<>();
        before.artifacts().forEach(artifacts::add);

        // Rebuild with the two keys added to every `calls` link, exactly as JavaCallEvidenceFactory mints
        // them. Values are chosen per-link from the shipped derivation's observable proxy so the STRING
        // POPULATION is realistic rather than one interned constant: `may` iff the link already carries
        // resolutionStrategy = declaring-class-fallback, which is the §5.3 biconditional.
        List<Link> rebuilt = new ArrayList<>();
        long callsLinks = 0;
        long mayLinks = 0;
        for (Link link : allLinks(before)) {
            if (!"calls".equals(link.type())) {
                rebuilt.add(link);
                continue;
            }
            callsLinks++;
            boolean fallback = "declaring-class-fallback"
                    .equals(String.valueOf(link.fields().get("resolutionStrategy")));
            if (fallback) {
                mayLinks++;
            }
            Map<String, Object> fields = new LinkedHashMap<>(link.fields());
            fields.put("invocationForm", new String("direct"));
            fields.put("targetResolution", new String(fallback ? "may" : "must"));
            rebuilt.add(new Link(link.id(), link.sourceId(), link.targetId(), link.type(),
                    link.confidence(), link.reason(), Map.copyOf(fields), link.producer(),
                    link.generationId(), link.evidence()));
        }

        InMemoryGraphSnapshot after = (InMemoryGraphSnapshot) new GraphSnapshotStore()
                .build(before.artifactGenerationId(), before.graphGenerationId(), artifacts, rebuilt);

        long beforeBytes = linkFieldsBytes(before);
        long afterBytes = linkFieldsBytes(after);

        System.out.println("=== 343 linkFields delta census ===");
        System.out.println("snapshot                : " + snapshotPath);
        System.out.println("graphGenerationId       : " + before.graphGenerationId());
        System.out.println("graph link count        : " + linkCount);
        System.out.println("calls links             : " + callsLinks
                + "  (F-CALLS-FRACTION = " + pct(callsLinks, linkCount) + " of the graph links)");
        System.out.println("  of which `may`        : " + mayLinks);
        System.out.println("  of which `must`       : " + (callsLinks - mayLinks));
        System.out.println("linkFields BEFORE bytes : " + beforeBytes
                + "  (342 published " + BASELINE_LINK_FIELDS_BYTES + ")");
        System.out.println("linkFields AFTER  bytes : " + afterBytes);
        System.out.println("delta bytes             : " + (afterBytes - beforeBytes)
                + "  (" + pct(afterBytes - beforeBytes, beforeBytes) + " of the column)");
        System.out.println("delta per calls link    : "
                + (callsLinks == 0 ? "n/a" : ((afterBytes - beforeBytes) / callsLinks) + " bytes"));

        // The census must actually have something to measure, or every number above is a zero dressed as
        // a finding.
        assertThat(callsLinks).as("the corpus must contain `calls` links").isPositive();
        assertThat(beforeBytes).as("the linkFields column must be non-empty").isPositive();
        assertThat(afterBytes)
                .as("adding two keys to every calls link cannot SHRINK the column; if it did, the walker "
                        + "is not measuring what this test thinks it is")
                .isGreaterThan(beforeBytes);
        // No cap is asserted. FR-011 sets none and this test invents none — the obligation is to publish
        // the number, and the number is on stdout above and in specs/343-calls-facet-honesty/evidence.md.
        assertThat(linkCount)
                .as("the delta is published against 342's baseline, so the link population must match; a "
                        + "different population makes the two numbers incomparable")
                .isEqualTo(BASELINE_GRAPH_LINK_COUNT);
    }

    private static long linkFieldsBytes(InMemoryGraphSnapshot snapshot) {
        return SnapshotColumnHeapWalker.run(snapshot).census()
                .column(LINK_FIELDS_COLUMN).exclusiveBytes();
    }

    private static List<Link> allLinks(GraphSnapshot snapshot) {
        List<Link> links = new ArrayList<>();
        snapshot.linksUnboundedScan().forEach(links::add);
        return links;
    }

    private static String pct(long numerator, long denominator) {
        if (denominator == 0) {
            return "n/a";
        }
        return String.format(java.util.Locale.ROOT, "%.2f%%", 100.0 * numerator / denominator);
    }
}
