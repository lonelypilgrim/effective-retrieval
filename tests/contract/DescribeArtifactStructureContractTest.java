package contract;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.structure.ArtifactIdentity;
import io.effective.retrieval.core.api.model.structure.ArtifactStructure;
import io.effective.retrieval.core.api.model.structure.RelationshipSummary;
import io.effective.retrieval.core.api.model.structure.UncertaintyView;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.DescribeArtifactStructureTool;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 058 — MCP contract for {@code describe_artifact_structure}: the tool
 * returns the stable {@link ArtifactStructure} envelope, resolves the subject via
 * {@code GraphSnapshot.artifact(id)} (generic fallback for a no-provider kind), and
 * reports {@code not_found} for an unknown id. The {@code linksUnboundedScan()}
 * prohibition (FR-004) is guarded at the unit level by ArtifactStructureServiceTest's
 * FakeSnapshot, which throws if it is ever called.
 */
class DescribeArtifactStructureContractTest {

    @Test
    void toolReturnsStableEnvelopeAndResolvesSubjectViaGenericFallback() {
        DescribeArtifactStructureTool tool = tool();

        ArtifactStructure structure = tool.handle(Map.of("artifactId", "spring.bean:orderRepo"));

        // Exact stable envelope fields, all non-null collections.
        assertThat(structure.generation()).isNotBlank();
        assertThat(structure.artifact()).isNotNull();
        assertThat(structure.artifact().id()).isEqualTo("spring.bean:orderRepo");
        assertThat(structure.artifact().kind()).isEqualTo("spring.bean");
        assertThat(structure.sections()).isNotNull();
        assertThat(structure.relationships()).isNotNull();
        assertThat(structure.evidence()).isNotNull();
        assertThat(structure.diagnostics()).isNotNull();
        assertThat(structure.truncation()).isNotNull();
        assertThat(structure.followupHandles()).isNotNull();

        // No provider for spring.bean → generic fallback + INFERRED, and the
        // denylisted raw field is never surfaced.
        // lightweight in-memory harness (addArtifacts without indexProject) → generation "in-memory"
        assertThat(structure.generation()).isEqualTo("in-memory");
        assertThat(structure.diagnostics()).extracting(Diagnostic::code)
                .contains("artifact_structure.generic_fallback");
        assertThat(structure.responseConfidence()).isEqualTo(Confidence.INFERRED);
        // the safe field is surfaced; the denylisted raw field is not
        assertThat(structure.sections()).anySatisfy(section -> {
            assertThat(section.items()).anyMatch(item -> "beanClass".equals(item.label())
                    && "com.example.orders.OrderRepository".equals(item.value()));
            assertThat(section.items()).noneMatch(item -> "content".equals(item.label()));
        });
    }

    @Test
    void unknownIdReportsNotFoundWithNoArtifactBlock() {
        ArtifactStructure structure = tool().handle(Map.of("artifactId", "spring.bean:missing"));

        assertThat(structure.artifact()).isNull();
        assertThat(structure.diagnostics()).extracting(Diagnostic::code)
                .containsExactly("artifact_structure.not_found");
        assertThat(structure.responseConfidence()).isEqualTo(Confidence.INFERRED);
    }

    @Test
    void schemaResourceIsLoadableFromClasspath() {
        assertThat(getClass().getClassLoader()
                .getResource("mcp/tools/describe_artifact_structure.schema.json")).isNotNull();
        assertThat(new DescribeArtifactStructureTool().name()).isEqualTo("describe_artifact_structure");
    }

    // ----- Feature 230 (US2): relationshipSummary payload + detailLevel collapse / clean parity -----

    private static ArtifactStructure structureWith(UncertaintyView uncertainty,
            RelationshipSummary relationshipSummary) {
        ArtifactIdentity identity = new ArtifactIdentity("java.method:S", "java.method", "m", "S", "S",
                "summary", "src/S.java:L1", "producer");
        return new ArtifactStructure("gen-1", identity, List.of(), List.of(), List.of(), List.of(), List.of(),
                List.of(), Confidence.EXACT)
                .withUncertainty(uncertainty)
                .withRelationshipSummary(relationshipSummary);
    }

    private static UncertaintyView nonCleanUncertainty() {
        return new UncertaintyView(false, 3, 0,
                List.of(new UncertaintyView.Link("a", "b", "calls/strategyA")), List.of(), 0, List.of(), true,
                1, "uncertainty@after=a|b", "note",
                List.of(new UncertaintyView.ReasonCount("calls/strategyA", 2),
                        new UncertaintyView.ReasonCount("calls/strategyB", 1)));
    }

    @Test
    @SuppressWarnings("unchecked")
    void payloadCarriesRelationshipSummaryAndCollapsedUncertaintyAtStandard() {
        ArtifactStructure structure = structureWith(nonCleanUncertainty(),
                new RelationshipSummary(110, List.of(new RelationshipSummary.KindCount("calls", 80),
                        new RelationshipSummary.KindCount("uses", 30))));

        Map<String, Object> payload = DescribeArtifactStructureTool.toPayload(structure, DetailLevel.STANDARD);

        // relationshipSummary additive block present with exact total + byKind.
        Map<String, Object> rs = (Map<String, Object>) payload.get("relationshipSummary");
        assertThat(rs.get("total")).isEqualTo(110);
        assertThat((List<Map<String, Object>>) rs.get("byKind")).containsExactly(
                Map.of("kind", "calls", "count", 80), Map.of("kind", "uses", "count", 30));
        // uncertainty COLLAPSED: {count, byReason} only, count == sum(byReason).
        Map<String, Object> unc = (Map<String, Object>) payload.get("uncertainty");
        assertThat(unc).containsOnlyKeys("count", "byReason");
        assertThat(unc.get("count")).isEqualTo(3);
        assertThat((List<Map<String, Object>>) unc.get("byReason")).containsExactly(
                Map.of("reason", "calls/strategyA", "count", 2),
                Map.of("reason", "calls/strategyB", "count", 1));
    }

    @Test
    @SuppressWarnings("unchecked")
    void fullDetailRetainsEnumeratedUncertainty() {
        ArtifactStructure structure = structureWith(nonCleanUncertainty(),
                new RelationshipSummary(1, List.of(new RelationshipSummary.KindCount("calls", 1))));

        Map<String, Object> payload = DescribeArtifactStructureTool.toPayload(structure, DetailLevel.FULL);

        Map<String, Object> unc = (Map<String, Object>) payload.get("uncertainty");
        assertThat(unc).containsKeys("heuristicLinks", "unpinnedCalls", "interfaceDispatchCount");
        assertThat(unc).doesNotContainKey("byReason");
    }

    @Test
    void cleanStructureAtStandardHasNoCollapsedBlockAndNoRelationshipSummary() {
        // US2 AC4 — clean uncertainty at standard detail: the existing clean shape (NO collapsed {count,
        // byReason} injected); empty relationships → no relationshipSummary (additive parity).
        UncertaintyView clean = new UncertaintyView(true, 0, 0, List.of(), List.of(), 0, List.of(), false, 0,
                null, null, List.of());
        ArtifactStructure structure = structureWith(clean, null);

        Map<String, Object> payload = DescribeArtifactStructureTool.toPayload(structure, DetailLevel.STANDARD);

        @SuppressWarnings("unchecked")
        Map<String, Object> unc = (Map<String, Object>) payload.get("uncertainty");
        // the clean shape is emitted (clean=true), NOT a collapsed {count, byReason} block.
        assertThat(unc).containsEntry("clean", true);
        assertThat(unc).doesNotContainKey("byReason");
        assertThat(payload).doesNotContainKey("relationshipSummary");
    }

    private static DescribeArtifactStructureTool tool() {
        RetrievalService service = new RetrievalService();
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("beanClass", "com.example.orders.OrderRepository");
        fields.put("content", "RAW BEAN XML SHOULD NOT LEAK");
        Evidence evidence = new Evidence("spring-beans", "applicationContext.xml", 4, 4, "orderRepo",
                "bean definition", Confidence.EXACT);
        Artifact bean = new Artifact("spring.bean:orderRepo", "spring.bean", "orders", "orderRepo",
                "orderRepo", "summary", "bean", "applicationContext.xml:L4", fields, "spring-beans",
                "artifacts-1", List.of(evidence));
        service.addArtifacts(List.of(bean));
        return new DescribeArtifactStructureTool(new McpRetrievalFacade(service));
    }
}
