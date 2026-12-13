package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.FileList;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Neighbor;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.NeighborList;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Subject;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Uncertainty;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 130 US2 (T026): a {@code assemble_fix_context} response with a neighbor list ≥ N (=8) emits
 * a sibling {@code neighborsDefaults} carrying the constant per-neighbor fields (Rule 3); a small list
 * stays self-describing (no defaults). Neighbors use the uniform {@code id}/{@code name}/{@code kind}
 * identity field names. Asserts on the production-compacted tree.
 */
class FixContextNeighborHoistTest {

    @SuppressWarnings("unchecked")
    private static Map<String, Object> callers(int neighborCount) {
        List<Neighbor> neighbors = new ArrayList<>();
        for (int i = 1; i <= neighborCount; i++) {
            // constant kind/confidence/resolutionStrategy/interfaceCoverage; varying id/name.
            neighbors.add(new Neighbor("java.method:a.Caller" + i + "#c()", "java.method",
                    "c" + i, "EXACT", "exact-member", null, false));
        }
        FixContextPacket packet = packet(new NeighborList(neighbors, false, 0, null));
        Map<String, Object> compacted =
                (Map<String, Object>) ResponseJson.compact(AssembleFixContextTool.toPayload(packet));
        return (Map<String, Object>) compacted.get("callers");
    }

    @Test
    void largeNeighborListHoistsConstantsIntoNeighborsDefaults() {
        Map<String, Object> callers = callers(10); // ≥ N=8

        assertThat(callers).containsKey("neighborsDefaults");
        @SuppressWarnings("unchecked")
        Map<String, Object> defaults = (Map<String, Object>) callers.get("neighborsDefaults");
        assertThat(defaults).containsEntry("kind", "java.method")
                .containsEntry("confidence", "EXACT")
                .containsEntry("resolutionStrategy", "exact-member")
                .containsEntry("interfaceCoverage", false);
        // per-neighbor varying fields remain on each element; hoisted keys are stripped.
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> neighbors = (List<Map<String, Object>>) callers.get("neighbors");
        assertThat(neighbors).hasSize(10);
        assertThat(neighbors.getFirst()).containsKeys("id", "name")
                .doesNotContainKeys("kind", "confidence", "resolutionStrategy", "interfaceCoverage");
        // uniform identity field names (no targetId/targetKind/targetName).
        assertThat(neighbors.getFirst()).doesNotContainKeys("targetId", "targetKind", "targetName");
    }

    @Test
    void smallNeighborListStaysSelfDescribing() {
        Map<String, Object> callers = callers(3); // < N=8
        assertThat(callers).doesNotContainKey("neighborsDefaults");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> neighbors = (List<Map<String, Object>>) callers.get("neighbors");
        assertThat(neighbors.getFirst()).containsEntry("kind", "java.method").containsEntry("confidence", "EXACT");
    }

    private static FixContextPacket packet(NeighborList callers) {
        Subject subject = new Subject("java.method:a.S#m()", "m", "a.S#m()", "java.method",
                "java.class:a.S", "a/S.java", 10, 20, "EXACT");
        NeighborList callees = new NeighborList(List.of(), false, 0, null);
        FileList empty = new FileList(List.of(), false, 0, null);
        Uncertainty uncertainty = new Uncertainty(0, 0, 0, 0);
        return new FixContextPacket(FixContextPacket.STATUS_OK, subject, callers, callees,
                null, false, empty, empty, uncertainty, null, null, FixContextPacket.CrossModule.EMPTY, null, null);
    }
}
