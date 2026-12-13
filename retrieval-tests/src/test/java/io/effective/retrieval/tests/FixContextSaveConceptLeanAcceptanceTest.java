package io.effective.retrieval.tests;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.fixcontext.ChangePacketReadModel;
import io.effective.retrieval.core.runtime.fixcontext.ChangePacketWire;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.fixcontext.FixContextReadModel;
import io.effective.retrieval.core.runtime.fixcontext.Intent;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.recommendtests.RecommendTestsReadModel;
import io.effective.retrieval.core.runtime.recommendtests.RecommendTestsResult;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * Feature 172 (US1, TQ-006/FR-008/SC-001) — the MANDATORY real-corpus acceptance check. On the
 * generation-verified OpenMRS index, a DEFAULT {@code assemble_fix_context(saveConcept)} call (NO token budget)
 * must return a packet whose embedded {@code testView} is bounded to top-K=5 per banner tier with 4-key
 * entries, so the emitted/compacted wire bytes drop MATERIALLY below the pre-172 83,003 B and {@code testView}
 * is NO LONGER the byte majority.
 *
 * <p>The probe loads the snapshot IN-PROCESS (NOT via the MCP {@code projectRoot} per-call path — the GAP-2
 * CORRECTION lesson) and measures the ACTUAL emitted bytes ({@code ResponseJson.compact(toWire)}), the SAME
 * compaction the MCP server + CLI apply before the agent sees the packet. SKIPPED unless the OpenMRS index is
 * present (mirrors {@code RecommendTestsRuntimeTest}); once gated in, the bounds are HARD assertions.
 */
class FixContextSaveConceptLeanAcceptanceTest {

    private static final String SAVE_CONCEPT =
            "java.method:org.openmrs.api.impl.ConceptServiceImpl#saveConcept(Concept)";

    /** The pre-172 row-083 saveConcept default-packet total (docs/tests benchmark, the regression baseline). */
    private static final int PRE_172_TOTAL_BYTES = 83_003;
    private static final ObjectMapper JSON = new ObjectMapper();

    private GraphSnapshot loadSnapshot() {
        Path root = Path.of(System.getProperty("er.openmrs.root", "/home/maks/projects/openmrs-core"));
        assumeTrue(Files.isDirectory(root), "OpenMRS source not present — skipping (manual corpus probe)");
        assumeTrue(Files.exists(IndexingCoordinator.graphSnapshotPath(root)),
                "OpenMRS not indexed — run `index` first; skipping");
        return new GraphSnapshotStore().load(IndexingCoordinator.graphSnapshotPath(root));
    }

    private FixContextPacket defaultPacket(GraphSnapshot g) {
        FixContextPacket base = new FixContextReadModel().assemble(g, SAVE_CONCEPT);
        assumeTrue(FixContextPacket.STATUS_OK.equals(base.status()), "saveConcept not OK in this index — skipping");
        RecommendTestsResult tests = new RecommendTestsReadModel().recommend(g, List.of(SAVE_CONCEPT), true, 50);
        // No token budget → the full evolved packet (bounded only by the 256 KiB ceiling), now with the leaned
        // embedded testView applied once at the top of assemble().
        return new ChangePacketReadModel().assemble(base, tests, null, Intent.NEUTRAL);
    }

    private static int compactedBytesOf(Object node) throws Exception {
        return JSON.writeValueAsBytes(ResponseJson.compact(node)).length;
    }

    @Test
    @SuppressWarnings("unchecked")
    void defaultSaveConceptPacketIsLeanAndTestViewIsNoLongerTheMajority() throws Exception {
        GraphSnapshot g = loadSnapshot();
        FixContextPacket packet = defaultPacket(g);

        Map<String, Object> wire = ChangePacketWire.toWire(packet);
        int totalBytes = compactedBytesOf(wire);

        // (a) total emitted bytes drop below HALF the pre-172 row-083 total (the regression is eliminated).
        assertThat(totalBytes)
                .as("total compacted wire bytes (pre-172 was %d)", PRE_172_TOTAL_BYTES)
                .isLessThan(PRE_172_TOTAL_BYTES / 2);
        // the stamped serializedByteSize equals the actual emitted bytes (measure == emit on the leaned packet).
        assertThat(packet.serializedByteSize()).isEqualTo(totalBytes);

        // (b) testView bytes are NO LONGER the majority: below max(callers, callees) section bytes.
        int testViewBytes = compactedBytesOf(wire.get("testView"));
        int callersBytes = compactedBytesOf(wire.get("callers"));
        int calleesBytes = compactedBytesOf(wire.get("callees"));
        assertThat(testViewBytes)
                .as("leaned testView %d must not dominate callers %d / callees %d",
                        testViewBytes, callersBytes, calleesBytes)
                .isLessThan(Math.max(callersBytes, calleesBytes));

        // (c) directEvidenceTests rendered to min(5, ce avail) + min(5, cn avail).
        Map<String, Object> tv = (Map<String, Object>) wire.get("testView");
        Map<String, Integer> counts = (Map<String, Integer>) tv.get("countsByTier");
        int ceAvail = counts.getOrDefault("call-evidence", 0);
        int cnAvail = counts.getOrDefault("class-naming", 0);
        List<Map<String, Object>> direct = (List<Map<String, Object>>) tv.get("directEvidenceTests");
        long renderedCe = direct.stream().filter(m -> "call-evidence".equals(m.get("tier"))).count();
        long renderedCn = direct.stream().filter(m -> "class-naming".equals(m.get("tier"))).count();
        assertThat(renderedCe).isEqualTo(Math.min(5, ceAvail));
        assertThat(renderedCn).isEqualTo(Math.min(5, cnAvail));
        // saveConcept is a high-fan-in subject: both tiers exceed 5, so exactly 10 direct entries are rendered.
        assumeTrue(ceAvail >= 5 && cnAvail >= 5, "saveConcept tiers below K in this index — skipping the ==10 pin");
        assertThat(direct).hasSize(10);

        // (d) the mandatory subject/callers/negativeConstraints content is present and intact.
        assertThat(((Map<String, Object>) wire.get("subject")).get("id")).isEqualTo(SAVE_CONCEPT);
        assertThat(wire).containsKey("callers");
        assertThat((List<?>) ((Map<String, Object>) wire.get("callers")).get("neighbors")).isNotEmpty();
        assertThat(wire).containsKey("negativeConstraints");

        // the embedded accounting is honest: a trimmed tier discloses the omitted count + the one-call follow-up.
        assertThat(tv).containsKeys("embeddedOmittedByTier", "embeddedFollowup");
        Map<String, Object> followup = (Map<String, Object>) tv.get("embeddedFollowup");
        assertThat(followup.get("tool")).isEqualTo("recommend_tests");
        assertThat(((Map<String, Object>) followup.get("args")).get("artifactIds"))
                .isEqualTo(List.of(SAVE_CONCEPT));
    }
}
