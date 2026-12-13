package io.effective.retrieval.core.runtime.architecture;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.runtime.index.IndexingManifest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 111 (US2) — bounded-by-construction guarantees: every enumerated list is capped at its constant,
 * carries {@code truncated=true}/exact {@code omittedCount}, the selected entries are exactly the
 * highest-count/highest-degree by the specified ordering, the scalar {@code totals} reflect the FULL counts
 * (NOT the capped lengths), the serialized response is ≤ the 256KB ceiling, and the throwing
 * {@code linksUnboundedScan} double is NEVER triggered on the read path (T010, FR-003/FR-012, SC-002).
 */
class ArchitectureReadModelBoundedTest {

    private static final int RESPONSE_SIZE_CEILING = 262_144;
    private final ArchitectureReadModel model = new ArchitectureReadModel();
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void everyEnumeratedListIsCappedWithExactOmittedCountWhileTotalsStayFull() throws Exception {
        int kinds = ArchitectureReadModel.MAX_KINDS + 7;
        int entrypoints = ArchitectureReadModel.MAX_ANCHORS + 11;
        int tables = ArchitectureReadModel.MAX_ANCHORS + 4;
        int roots = ArchitectureReadModel.MAX_ROOTS + 6;
        int diagnostics = ArchitectureReadModel.MAX_DIAGNOSTICS + 9;

        ArchitectureFixtures.Builder builder = ArchitectureFixtures.builder();
        Map<String, Integer> kindCounts = new LinkedHashMap<>();
        // N distinct kinds, each with one artifact; entrypoint-role artifacts; tables; degrees vary by links.
        for (int i = 0; i < kinds; i++) {
            String kind = String.format("k%03d.kind", i);
            String id = kind + ":a" + i;
            builder.add(id, kind, "a" + i, null);
            kindCounts.merge(kind, 1, Integer::sum);
        }
        for (int i = 0; i < entrypoints; i++) {
            String id = "java.class:ctrl" + String.format("%03d", i);
            builder.add(id, "java.class", "ctrl" + i, ArchitecturalRole.CONTROLLER);
            kindCounts.merge("java.class", 1, Integer::sum);
            // give each a distinct degree so the ordering is unambiguous.
            for (int d = 0; d <= i; d++) {
                builder.link(id, "java.class:ctrl" + String.format("%03d", (i + d + 1) % entrypoints), "calls");
            }
        }
        for (int i = 0; i < tables; i++) {
            String id = "db.table:t" + String.format("%03d", i);
            builder.add(id, "db.table", "t" + i, null);
            kindCounts.merge("db.table", 1, Integer::sum);
        }

        Map<String, Integer> rootCounts = new LinkedHashMap<>();
        for (int i = 0; i < roots; i++) {
            rootCounts.put("root-" + String.format("%03d", i), roots - i);
        }
        List<Diagnostic> diags = new ArrayList<>();
        for (int i = 0; i < diagnostics; i++) {
            diags.add(new Diagnostic("code.d" + String.format("%03d", i), DiagnosticSeverity.WARN,
                    "msg", List.of(), null, List.of(), "action", ArchitectureFixtures.GEN, "test"));
        }

        GraphSnapshot snapshot = builder.buildNoUnboundedScan();   // throws on any linksUnboundedScan
        int totalArtifacts = kinds + entrypoints + tables;
        IndexingManifest manifest = new IndexingManifest(ArchitectureFixtures.GEN, totalArtifacts,
                kindCounts, List.of(), diags, List.of(), "2026-06-02T00:00:00Z", rootCounts, Map.of());

        ArchitectureOverview overview = model.overview(snapshot, manifest, null);

        // Caps + truncation + exact omittedCount.
        assertThat(overview.kinds().entries()).hasSize(ArchitectureReadModel.MAX_KINDS);
        assertThat(overview.kinds().truncated()).isTrue();
        assertThat(overview.kinds().omittedCount())
                .isEqualTo(kindCounts.size() - ArchitectureReadModel.MAX_KINDS);

        assertThat(overview.entrypoints().anchors()).hasSize(ArchitectureReadModel.MAX_ANCHORS);
        assertThat(overview.entrypoints().truncated()).isTrue();
        assertThat(overview.entrypoints().omittedCount())
                .isEqualTo(entrypoints - ArchitectureReadModel.MAX_ANCHORS);

        assertThat(overview.persistence().anchors()).hasSize(ArchitectureReadModel.MAX_ANCHORS);
        assertThat(overview.persistence().omittedCount())
                .isEqualTo(tables - ArchitectureReadModel.MAX_ANCHORS);

        assertThat(overview.roots().originCounts()).hasSize(ArchitectureReadModel.MAX_ROOTS);
        assertThat(overview.roots().truncated()).isTrue();
        assertThat(overview.roots().omittedCount()).isEqualTo(roots - ArchitectureReadModel.MAX_ROOTS);

        assertThat(overview.uncertainty().codes()).hasSize(ArchitectureReadModel.MAX_DIAGNOSTICS);
        assertThat(overview.uncertainty().truncated()).isTrue();
        assertThat(overview.uncertainty().omittedCount())
                .isEqualTo(diagnostics - ArchitectureReadModel.MAX_DIAGNOSTICS);

        // Scalar totals reflect the FULL counts (NOT the capped lengths).
        assertThat(overview.totals().artifactCount()).isEqualTo((long) totalArtifacts);
        assertThat(overview.totals().distinctKinds()).isEqualTo(kindCounts.size());
        assertThat(overview.totals().distinctRoots()).isEqualTo(roots);

        // The selected entrypoints are the highest-degree ones (ctrl with most outgoing calls).
        // ctrl i has i+1 outgoing links; the top entry must be the highest index.
        assertThat(overview.entrypoints().anchors().get(0).id())
                .isEqualTo("java.class:ctrl" + String.format("%03d", entrypoints - 1));

        // Roots keep the highest-count roots: root-000 has the highest count (roots), so it must be present.
        assertThat(overview.roots().originCounts()).containsKey("root-000");

        // Serialized response is within the 256KB ceiling.
        byte[] serialized = json.writeValueAsBytes(overview);
        assertThat(serialized.length).isLessThanOrEqualTo(RESPONSE_SIZE_CEILING);
    }

    @Test
    void pathologicalLongIdsAreTrimmedToStayWithinTheSerializedSizeCeiling() throws Exception {
        // The COUNT caps alone do not bound serialized BYTES: 100 anchors with ~4KB ids/names would exceed
        // 256KB. The read model must trim the anchor lists (re-marking truncated/omittedCount) until it fits.
        String pad4k = "x".repeat(3_900);
        ArchitectureFixtures.Builder builder = ArchitectureFixtures.builder();
        // > MAX_ANCHORS controllers, security rules, and tables, each with a long id + long name.
        for (int i = 0; i < ArchitectureReadModel.MAX_ANCHORS + 5; i++) {
            String suffix = String.format("%03d", i) + pad4k;
            builder.add("java.class:ctrl" + suffix, "java.class", "name" + suffix,
                    ArchitecturalRole.CONTROLLER);
            builder.add("security.rule:rule" + suffix, "security.rule", "name" + suffix, null);
            builder.add("db.table:tab" + suffix, "db.table", "name" + suffix, null);
        }
        GraphSnapshot snapshot = builder.buildNoUnboundedScan();

        ArchitectureOverview overview = model.overview(snapshot, null, null);

        // The serialized response fits within the ceiling AFTER trimming.
        byte[] serialized = json.writeValueAsBytes(overview);
        assertThat(serialized.length).isLessThanOrEqualTo(RESPONSE_SIZE_CEILING);
        // Trimming preserves the headline totals (the scalar answer is never dropped).
        assertThat(overview.totals().artifactCount()).isEqualTo((long) (ArchitectureReadModel.MAX_ANCHORS + 5) * 3);
        // topDegree is the first list trimmed → it is truncated.
        assertThat(overview.topDegree().truncated()).isTrue();
        // No anchor list exceeds its count cap regardless of trimming.
        assertThat(overview.entrypoints().anchors().size()).isLessThanOrEqualTo(ArchitectureReadModel.MAX_ANCHORS);
        assertThat(overview.security().anchors().size()).isLessThanOrEqualTo(ArchitectureReadModel.MAX_ANCHORS);
    }

    @Test
    void linkTypesRolesSecurityAndTopDegreeAreEachCappedWithExactOmittedCount() {
        int linkTypes = ArchitectureReadModel.MAX_LINK_TYPES + 3;
        int roles = ArchitectureReadModel.MAX_ROLES + 2;
        int securityRules = ArchitectureReadModel.MAX_ANCHORS + 6;
        // topDegree enumerates ALL artifacts; with > MAX_ANCHORS artifacts it must cap.
        int extraNodes = ArchitectureReadModel.MAX_ANCHORS + 10;

        ArchitectureFixtures.Builder builder = ArchitectureFixtures.builder();
        builder.add("java.class:hub", "java.class", "hub", null);
        // Distinct link TYPES: hub -> N sinks, each link a distinct type.
        for (int i = 0; i < linkTypes; i++) {
            String sink = "java.class:sink" + String.format("%03d", i);
            builder.add(sink, "java.class", "sink" + i, null);
            builder.link("java.class:hub", sink, String.format("lt%03d.type", i));
        }
        // Distinct ROLES: one artifact per role.
        for (int i = 0; i < roles; i++) {
            builder.add("java.class:role" + i, "java.class", "role" + i, "role.r" + String.format("%03d", i));
        }
        // Security rules (> MAX_ANCHORS).
        for (int i = 0; i < securityRules; i++) {
            builder.add("security.rule:s" + String.format("%03d", i), "security.rule", "s" + i, null);
        }
        // Extra plain nodes so total artifacts (and topDegree candidates) exceed MAX_ANCHORS.
        for (int i = 0; i < extraNodes; i++) {
            builder.add("java.class:n" + String.format("%03d", i), "java.class", "n" + i, null);
        }
        GraphSnapshot snapshot = builder.buildNoUnboundedScan();

        ArchitectureOverview overview = model.overview(snapshot, null, null);

        assertThat(overview.linkTypes().entries()).hasSize(ArchitectureReadModel.MAX_LINK_TYPES);
        assertThat(overview.linkTypes().truncated()).isTrue();
        assertThat(overview.linkTypes().omittedCount())
                .isEqualTo(linkTypes - ArchitectureReadModel.MAX_LINK_TYPES);

        assertThat(overview.roles().entries()).hasSize(ArchitectureReadModel.MAX_ROLES);
        assertThat(overview.roles().truncated()).isTrue();
        // roles include the explicit roles + role.unknown for the unroled artifacts; the FULL distinct count
        // drives omittedCount (= distinctRoles - cap).
        assertThat(overview.roles().omittedCount())
                .isEqualTo(overview.totals().distinctRoles() - ArchitectureReadModel.MAX_ROLES);

        assertThat(overview.security().anchors()).hasSize(ArchitectureReadModel.MAX_ANCHORS);
        assertThat(overview.security().truncated()).isTrue();
        assertThat(overview.security().omittedCount())
                .isEqualTo(securityRules - ArchitectureReadModel.MAX_ANCHORS);

        assertThat(overview.topDegree().anchors()).hasSize(ArchitectureReadModel.MAX_ANCHORS);
        assertThat(overview.topDegree().truncated()).isTrue();
        // All artifacts are topDegree candidates; omittedCount = totalArtifacts - cap.
        assertThat(overview.topDegree().omittedCount())
                .isEqualTo((int) overview.totals().artifactCount() - ArchitectureReadModel.MAX_ANCHORS);
    }
}
