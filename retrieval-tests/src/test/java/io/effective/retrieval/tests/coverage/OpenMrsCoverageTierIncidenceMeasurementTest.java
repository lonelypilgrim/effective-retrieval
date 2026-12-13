package io.effective.retrieval.tests.coverage;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.smell.SmellFinding;
import io.effective.retrieval.core.runtime.smells.DetectSmellsRequest;
import io.effective.retrieval.core.runtime.smells.GraphSmellService;
import io.effective.retrieval.core.runtime.coverage.TestCoverageReadModel;
import io.effective.retrieval.core.runtime.coverage.TestCoverageView;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.graph.snapshot.ImpactTraversalResult;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * ROADMAP #123 pre-spec INCIDENCE measurement (read-only, assume-gated on a real openmrs-core index).
 *
 * <p>The row's precondition: on a real corpus, count the {@code java.class}/{@code java.method} artifacts
 * that {@code coverage.untested-impact} SILENCES on a naming-only match — impactCount &gt;= 25 AND
 * {@code callEvidenceCount == 0} AND {@code namingOnlyCount &gt; 0}. If that set is empty the row says
 * ship the dual metric and skip the band change.
 *
 * <p>Mirrors {@code OpenMrsO1GateMeasurementTest}: results are written to {@code target/} (never tracked
 * {@code specs/}).
 */
class OpenMrsCoverageTierIncidenceMeasurementTest {

    private static final int MIN_IMPACT = 25; // GraphSmellService.UNTESTED_IMPACT_MIN_COUNT
    private static final int DEPTH = RetrievalControls.defaults().maxDepth();
    private static final String KIND_JAVA_CLASS = "java.class";
    private static final String KIND_JAVA_METHOD = "java.method";

    @Test
    void measureTierBlindSilencingIncidence() throws IOException {
        Path root = Path.of(System.getProperty("er.openmrs.root",
                System.getProperty("user.home") + "/projects/samples/openmrs-core"));
        assumeTrue(Files.exists(IndexingCoordinator.graphSnapshotPath(root)),
                "openmrs-core not indexed — run `index` first; skipping the #123 incidence measurement");
        GraphSnapshot snapshot = new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(root));

        GraphTraversalService traversal = new GraphTraversalService();
        TestCoverageReadModel coverage = new TestCoverageReadModel();

        long candidates = 0;          // class/method with >=1 direct inbound edge
        long impactQualified = 0;     // ... and impactCount >= MIN_IMPACT
        long zeroEntries = 0;         // ... and entries().size() == 0  -> flagged TODAY
        long silencedNamingOnly = 0;  // ... and callEvidenceCount == 0 && namingOnlyCount > 0 -> THE ROW
        long callCovered = 0;         // ... and callEvidenceCount > 0  -> genuinely covered
        long nonOkView = 0;           // ... and view.status() != ok
        long silencedMethods = 0;
        long silencedClasses = 0;
        List<String> samples = new ArrayList<>();
        List<String> silencedIds = new ArrayList<>();   // SC-001: must all be flagged after the change
        List<String> callCoveredIds = new ArrayList<>(); // SC-002: none may become flagged

        for (Artifact artifact : snapshot.artifacts()) {
            String kind = artifact.kind();
            if (!KIND_JAVA_CLASS.equals(kind) && !KIND_JAVA_METHOD.equals(kind)) {
                continue;
            }
            String id = artifact.id();
            if (!snapshot.linksTo(id).iterator().hasNext()) {
                continue;
            }
            candidates++;
            ImpactTraversalResult impact = traversal.findImpacted(snapshot, id, DEPTH);
            int impactCount = impact.hops().size();
            if (impactCount < MIN_IMPACT) {
                continue;
            }
            impactQualified++;
            TestCoverageView view = coverage.coverage(snapshot, id);
            if (!TestCoverageView.STATUS_OK.equals(view.status())) {
                nonOkView++;
                continue;
            }
            if (view.entries().isEmpty()) {
                zeroEntries++;
                continue;
            }
            int call = view.notes() == null ? 0 : view.notes().callEvidenceCount();
            int naming = view.notes() == null ? 0 : view.notes().namingOnlyCount();
            if (call > 0) {
                callCovered++;
                callCoveredIds.add(id);
                continue;
            }
            if (naming > 0) {
                silencedNamingOnly++;
                silencedIds.add(id);
                if (KIND_JAVA_METHOD.equals(kind)) {
                    silencedMethods++;
                } else {
                    silencedClasses++;
                }
                if (samples.size() < 25) {
                    samples.add(id + "  impact=" + impactCount + " naming=" + naming);
                }
            }
        }

        StringBuilder report = new StringBuilder();
        report.append("# ROADMAP #123 incidence — openmrs-core\n\n");
        report.append("root=").append(root).append('\n');
        report.append("artifacts=").append(snapshot.artifactCount()).append('\n');
        report.append("minImpact=").append(MIN_IMPACT).append(" depth=").append(DEPTH).append("\n\n");
        report.append("candidates(class/method with inbound)=").append(candidates).append('\n');
        report.append("impactQualified(>=").append(MIN_IMPACT).append(")=").append(impactQualified).append('\n');
        report.append("  nonOkView=").append(nonOkView).append('\n');
        report.append("  zeroEntries (FLAGGED today)=").append(zeroEntries).append('\n');
        report.append("  callEvidenceCount>0 (genuinely covered)=").append(callCovered).append('\n');
        report.append("  SILENCED naming-only (callEvidence==0 && naming>0)=").append(silencedNamingOnly)
                .append(" [methods=").append(silencedMethods)
                .append(", classes=").append(silencedClasses).append("]\n\n");
        report.append("## samples\n");
        for (String s : samples) {
            report.append("- ").append(s).append('\n');
        }

        // ===== SC-001/SC-002: run the REAL detector over the same corpus and check both directions =====
        // The census above replays the read model, so it is invariant across this change by construction —
        // it says which artifacts SHOULD flip, never whether they did. Only the detector can answer that.
        Set<String> flagged = new HashSet<>();
        for (SmellFinding f : new GraphSmellService().detectSmells(snapshot, "CURRENT",
                new DetectSmellsRequest(null, Set.of(GraphSmellService.KIND_UNTESTED_IMPACT),
                        Integer.MAX_VALUE, null, null)).findings()) {
            flagged.addAll(f.subjects());
        }
        List<String> silencedNotFlagged = silencedIds.stream().filter(id -> !flagged.contains(id)).toList();
        List<String> callCoveredButFlagged = callCoveredIds.stream().filter(flagged::contains).toList();

        report.append("\n## SC-001 / SC-002 — the detector, run on this corpus\n");
        report.append("untestedImpactFindings=").append(flagged.size()).append('\n');
        report.append("SC-001 previously-silenced artifacts NOW flagged=")
                .append(silencedIds.size() - silencedNotFlagged.size()).append(" of ")
                .append(silencedIds.size()).append('\n');
        report.append("SC-002 call-evidence-covered artifacts FALSELY flagged=")
                .append(callCoveredButFlagged.size()).append(" of ").append(callCoveredIds.size()).append('\n');

        Path out = Path.of("target", "roadmap-123-incidence-openmrs.md");
        Files.createDirectories(out.getParent());
        Files.writeString(out, report.toString(), StandardCharsets.UTF_8);
        System.out.println(report);

        // SC-001: every artifact the census says was silenced is now flagged.
        assertThat(silencedNotFlagged).isEmpty();
        // SC-002: zero false additions — nothing a test actually reaches becomes flagged.
        assertThat(callCoveredButFlagged).isEmpty();
        // SC-002, the EXACTNESS half — published as "after = before + silenced, exactly" and, until the
        // final review pointed it out, only ever read off the report by hand. The change adds precisely
        // the predicted findings and nothing else.
        assertThat(flagged).hasSize((int) zeroEntries + silencedIds.size());
    }
}
