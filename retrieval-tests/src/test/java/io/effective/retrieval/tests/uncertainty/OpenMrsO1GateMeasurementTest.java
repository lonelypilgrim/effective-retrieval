package io.effective.retrieval.tests.uncertainty;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.uncertainty.UncertaintyBlock;
import io.effective.retrieval.core.runtime.uncertainty.UncertaintyReadModel;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Feature 167 (T039) — the HARD O1 real-corpus gate measurement. Assume-gated on a REAL openmrs-core index
 * (mirrors {@code ChangeRiskRuntimeTest}). Measures the EXACT/INFERRED/HEURISTIC fraction of {@code calls}
 * links AND the fraction of {@code java.method} fix-context subjects that are {@code clean} under the O1
 * definition. Results are written to {@code target/} (NOT tracked specs/ — the 166 I-3 lesson) for the
 * orchestrator to fold into specs/167-uncertainty-surfacing/ANALYSIS.md.
 */
class OpenMrsO1GateMeasurementTest {

    private static final UncertaintyReadModel MODEL = new UncertaintyReadModel();

    private GraphSnapshot loadSnapshot() {
        Path root = Path.of(System.getProperty("er.openmrs.root", "/home/maks/projects/openmrs-core"));
        assumeTrue(Files.exists(IndexingCoordinator.graphSnapshotPath(root)),
                "OpenMRS not indexed — run `index` first; skipping the O1 measurement");
        return new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(root));
    }

    @Test
    void measureCallsBandFractionsAndCleanSubjectFraction() throws IOException {
        GraphSnapshot snapshot = loadSnapshot();

        long exact = 0;
        long manual = 0;
        long inferred = 0;
        long heuristic = 0;
        long totalCalls = 0;
        for (Link link : snapshot.linksUnboundedScan()) {
            if (!"calls".equals(link.type())) {
                continue;
            }
            totalCalls++;
            switch (link.confidence()) {
                case EXACT -> exact++;
                case MANUAL -> manual++;
                case INFERRED -> inferred++;
                case HEURISTIC -> heuristic++;
            }
        }

        long methodSubjects = 0;
        long cleanSubjects = 0;
        long heuristicSubjects = 0;
        long unpinnedSubjects = 0;
        long interfaceDispatchSubjects = 0;
        for (Artifact artifact : snapshot.artifacts()) {
            if (!"java.method".equals(artifact.kind())) {
                continue;
            }
            methodSubjects++;
            UncertaintyBlock block = MODEL.compose(snapshot, artifact);
            if (block.clean()) {
                cleanSubjects++;
            }
            if (block.heuristicLinkCount() > 0) {
                heuristicSubjects++;
            }
            if (!block.unpinnedCalls().isEmpty()) {
                unpinnedSubjects++;
            }
            if (block.interfaceDispatchCount() > 0) {
                interfaceDispatchSubjects++;
            }
        }

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("corpus", "openmrs-core");
        report.put("totalCallsLinks", totalCalls);
        report.put("callsExact", exact);
        report.put("callsManual", manual);
        report.put("callsInferred", inferred);
        report.put("callsHeuristic", heuristic);
        report.put("fractionExact", fraction(exact, totalCalls));
        report.put("fractionManual", fraction(manual, totalCalls));
        report.put("fractionInferred", fraction(inferred, totalCalls));
        report.put("fractionHeuristic", fraction(heuristic, totalCalls));
        report.put("javaMethodSubjects", methodSubjects);
        report.put("cleanSubjects", cleanSubjects);
        report.put("fractionClean", fraction(cleanSubjects, methodSubjects));
        report.put("heuristicSubjects", heuristicSubjects);
        report.put("unpinnedSubjects", unpinnedSubjects);
        report.put("interfaceDispatchSubjects", interfaceDispatchSubjects);

        Path out = Path.of("target", "uncertainty-o1-openmrs.json");
        Files.createDirectories(out.getParent());
        Files.writeString(out, new com.fasterxml.jackson.databind.ObjectMapper()
                .writerWithDefaultPrettyPrinter().writeValueAsString(report));
        System.out.println("O1 GATE MEASUREMENT >>> " + report + " <<<");
    }

    private static double fraction(long n, long total) {
        return total == 0 ? 0.0 : Math.round((double) n / total * 10000.0) / 10000.0;
    }
}
