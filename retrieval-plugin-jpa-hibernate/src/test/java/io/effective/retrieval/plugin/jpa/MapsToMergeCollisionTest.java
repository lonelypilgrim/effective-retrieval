package io.effective.retrieval.plugin.jpa;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.version.ConflictState;
import io.effective.retrieval.core.api.version.FrameworkSelection;
import io.effective.retrieval.core.api.version.FrameworkSelectionStore;
import io.effective.retrieval.core.api.version.SupportLevel;
import io.effective.retrieval.core.api.version.VersionScope;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * 122 T060 [US4]: maps_to merge-collision (D5 must-nail #5). Two same-id / same-table {@code maps_to}
 * links carrying DIFFERING {@code frameworkDecisionId} values are merged by {@link Link#merge}, which
 * deterministically keeps the MAX-CONFIDENCE link's fields (and therefore its decision id) — NO
 * fabricated/blended id. BOTH original file-scope decisions remain independently inspectable in the
 * store (the link merge does not erase them). This is acceptable per D5 because the underlying entity
 * artifacts conflict at dedup first; the link merge is the downstream, lossless tie-break.
 */
class MapsToMergeCollisionTest {

    private static final String LINK_ID = "jpa.entity:com.acme.Patient:maps_to:db.table:patient";
    private static final String DECISION_A =
            "jpa-hibernate:jakarta-persistence:persistence-api:file:moduleA/src/main/java/com/acme/Patient.java";
    private static final String DECISION_B =
            "jpa-hibernate:jakarta-persistence:persistence-api:file:moduleB/src/main/java/com/acme/Patient.java";

    @Test
    void mergeKeepsMaxConfidenceLinkDecisionIdAndBothStoreDecisionsRemain() {
        // The two file-scope decisions are independently registered in the store...
        FrameworkSelectionStore store = FrameworkSelectionStore.empty();
        store.registerConflict(DECISION_A, fileDecision(DECISION_A,
                "moduleA/src/main/java/com/acme/Patient.java", "jpa-javax"));
        store.registerConflict(DECISION_B, fileDecision(DECISION_B,
                "moduleB/src/main/java/com/acme/Patient.java", "jpa-jakarta"));

        // ...and two maps_to links for the same id/table carry the two differing decision ids.
        Link lower = mapsTo(Confidence.INFERRED, DECISION_A);
        Link higher = mapsTo(Confidence.EXACT, DECISION_B);

        Link merged = Link.merge(List.of(lower, higher));

        // Deterministically keeps the MAX-confidence (EXACT) link's decision id — no blended id.
        assertThat(merged.confidence()).isEqualTo(Confidence.EXACT);
        assertThat(merged.fields().get("frameworkDecisionId")).isEqualTo(DECISION_B);
        // Order-independence of the merge tie-break.
        assertThat(Link.merge(List.of(higher, lower)).fields().get("frameworkDecisionId")).isEqualTo(DECISION_B);

        // BOTH file-scope decisions remain inspectable in the store after the link merge.
        assertThat(store.get(DECISION_A)).isPresent();
        assertThat(store.get(DECISION_B)).isPresent();
    }

    private Link mapsTo(Confidence confidence, String decisionId) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("table", "patient");
        fields.put("frameworkDecisionId", decisionId);
        Evidence evidence = new Evidence("jpa-hibernate", "x", 1, 2, "patient", "maps_to", confidence);
        return new Link(LINK_ID, "jpa.entity:com.acme.Patient", "db.table:patient", "maps_to",
                confidence, "entity maps to table", Map.copyOf(fields), "jpa-hibernate", "gen-1",
                List.of(evidence));
    }

    private FrameworkSelection fileDecision(String decisionId, String relpath, String band) {
        return new FrameworkSelection(decisionId, "jpa-hibernate", "jakarta-persistence", "persistence-api",
                new VersionScope(VersionScope.ScopeType.FILE, relpath), band, null, SupportLevel.UNKNOWN,
                Confidence.INFERRED, ConflictState.NONE, List.of(), List.of());
    }
}
