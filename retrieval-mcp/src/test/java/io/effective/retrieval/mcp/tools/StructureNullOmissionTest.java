package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.structure.ArtifactIdentity;
import io.effective.retrieval.core.api.model.structure.ArtifactStructure;
import io.effective.retrieval.core.api.model.structure.StructureSection;
import io.effective.retrieval.core.api.model.structure.StructureSectionItem;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 130 US2 (T025): a {@code describe_artifact_structure} response whose section items lack a
 * line/target/details omits those keys — no {@code null}/{@code {}} reaches the wire. The wide
 * {@link StructureSectionItem} record carries 8 fields; a {@code fact} item built via
 * {@link StructureSectionItem#of} leaves five of them null/empty. Asserts on the production-compacted
 * tree ({@link ResponseJson#compact}).
 */
class StructureNullOmissionTest {

    @SuppressWarnings("unchecked")
    private static Map<String, Object> firstItem(ArtifactStructure structure) {
        Map<String, Object> compacted =
                (Map<String, Object>) ResponseJson.compact(DescribeArtifactStructureTool.toPayload(structure));
        List<Map<String, Object>> sections = (List<Map<String, Object>>) compacted.get("sections");
        List<Map<String, Object>> items = (List<Map<String, Object>>) sections.getFirst().get("items");
        return items.getFirst();
    }

    @Test
    void factItemOmitsLineTargetConfidenceAndEmptyDetails() {
        StructureSectionItem fact = StructureSectionItem.of("containingType", "fact",
                "org.openmrs.api.impl.PatientServiceImpl");
        ArtifactStructure structure = structure(List.of(fact, StructureSectionItem.of("visibility", "fact", "public")));

        Map<String, Object> item = firstItem(structure);
        assertThat(item).containsOnlyKeys("label", "kind", "value");
        assertThat(item).doesNotContainKeys("line", "artifactId", "targetId", "confidence", "details");
    }

    @Test
    void itemWithRealLineAndConfidenceKeepsThoseKeys() {
        // A non-fact item that DOES populate line/artifactId/confidence keeps exactly those.
        StructureSectionItem member = new StructureSectionItem("savePatient", "member",
                "void savePatient(Patient)", 128, "java.method:a.S#savePatient(Patient)", null,
                Confidence.EXACT, Map.of());
        ArtifactStructure structure = structure(List.of(member));

        Map<String, Object> item = firstItem(structure);
        assertThat(item).containsKeys("label", "kind", "value", "line", "artifactId", "confidence");
        // targetId (null) and details ({}) are still omitted.
        assertThat(item).doesNotContainKeys("targetId", "details");
        assertThat(item).containsEntry("line", 128).containsEntry("confidence", "EXACT");
    }

    private static ArtifactStructure structure(List<StructureSectionItem> items) {
        ArtifactIdentity identity = new ArtifactIdentity(
                "java.class:org.openmrs.api.impl.PatientServiceImpl", "java.class", "api",
                "PatientServiceImpl", "org.openmrs.api.impl.PatientServiceImpl", "summary",
                "api/src/main/java/org/openmrs/api/impl/PatientServiceImpl.java:L87-L1399", "java-source");
        StructureSection section = new StructureSection("declaration", "Declaration", items, null);
        return new ArtifactStructure("generation-structure", identity, List.of(section),
                List.of(), List.of(), List.of(), List.of(), List.of(), Confidence.EXACT);
    }
}
