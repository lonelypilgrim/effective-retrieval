package io.effective.retrieval.tests.output;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.FlowExplanationResult;
import io.effective.retrieval.core.api.model.FlowStep;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactHop;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.api.model.ResponseConfidence;
import io.effective.retrieval.core.api.model.structure.ArtifactIdentity;
import io.effective.retrieval.core.api.model.structure.ArtifactStructure;
import io.effective.retrieval.core.api.model.structure.Direction;
import io.effective.retrieval.core.api.model.structure.StructureRelationship;
import io.effective.retrieval.core.api.output.ArtifactRefFactory;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.FileList;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Neighbor;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.NeighborList;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Subject;
import io.effective.retrieval.core.runtime.fixcontext.FixContextPacket.Uncertainty;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalService.TraceHop;
import io.effective.retrieval.core.runtime.service.RetrievalService.TracePathResult;
import io.effective.retrieval.mcp.render.TracePathRenderer;
import io.effective.retrieval.mcp.tools.AssembleFixContextTool;
import io.effective.retrieval.mcp.tools.DescribeArtifactStructureTool;
import io.effective.retrieval.mcp.tools.ExplainFlowTool;
import io.effective.retrieval.mcp.tools.ImpactTool;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 130 (T038 / SC-002) — extends the losslessness proof beyond search to the composite tools
 * (impact, flow). Each hop/step is the uniform compact ArtifactRef built from a flat
 * {@code sourceLocation} string; the consumer reconstruction restores {@code artifactId = id},
 * {@code sourceLocation = location.path}, and (under Rule 2a) {@code qualifiedName = id-suffix} when
 * absent. The reconstructed reference must recover every information-bearing identity field.
 */
class CompositeToolReconstructionRoundTripTest {

    @Test
    @SuppressWarnings("unchecked")
    void impactHopRefReconstructsToOriginalIdentity() {
        ImpactHop hop = new ImpactHop(
                "java.method:com.acme.OrderService#save(Order)", "java.method", "save",
                1, "called_by", "src/main/java/com/acme/OrderService.java:L10-L20", Confidence.INFERRED);
        ImpactResult result = new ImpactResult(
                "java.method:com.acme.OrderDao#persist(Order)", List.of(hop),
                GenerationFreshnessState.CURRENT, null, List.of());

        Map<String, Object> payload = (Map<String, Object>) ResponseJson.compact(ImpactTool.toPayload(result));
        List<Map<String, Object>> impacted = (List<Map<String, Object>>) payload.get("impacted");
        Map<String, Object> ref = impacted.get(0);

        assertReconstructs(ref, hop.artifactId(), "save", null,
                "src/main/java/com/acme/OrderService.java");
        // traversal-specific fields survive verbatim.
        assertThat(ref.get("hopDistance")).isEqualTo(1);
        assertThat(ref.get("linkType")).isEqualTo("called_by");
    }

    @Test
    @SuppressWarnings("unchecked")
    void flowStepRefReconstructsIncludingRetainedQualifiedName() {
        // displayName != qualifiedName, and qualifiedName != id-suffix → qualifiedName is RETAINED.
        FlowStep step = new FlowStep(
                1, 1, "java.method:com.acme.Entry#run()",
                "spring.bean:orderService", "spring.bean", "orderService",
                "com.acme.OrderServiceImpl", "role.service", "link-1", "calls",
                Confidence.EXACT, 1.0, "bean injection", "spring-beans", "gen-1",
                "src/main/java/com/acme/OrderServiceImpl.java:L5-L40", List.of(), "READ_WRITE");
        FlowExplanationResult result = new FlowExplanationResult(
                "java.method:com.acme.Entry#run()", "gen-1", GenerationFreshnessState.CURRENT,
                "flow", List.of(step), null, List.of());

        Map<String, Object> payload = (Map<String, Object>) ResponseJson.compact(ExplainFlowTool.toPayload(result));
        List<Map<String, Object>> steps = (List<Map<String, Object>>) payload.get("steps");
        Map<String, Object> ref = steps.get(0);

        // spring.bean qualifiedName is NOT the id-suffix ⇒ retained verbatim (FR-003).
        assertThat(ref.get("qualifiedName")).isEqualTo("com.acme.OrderServiceImpl");
        assertReconstructs(ref, step.artifactId(), "orderService", "com.acme.OrderServiceImpl",
                "src/main/java/com/acme/OrderServiceImpl.java");
        assertThat(ref.get("linkType")).isEqualTo("calls");
        assertThat(ref.get("accessMode")).isEqualTo("READ_WRITE");
    }

    @Test
    @SuppressWarnings("unchecked")
    void javaMethodFlowStepOmitsAndRecoversQualifiedNameUnderRule2a() {
        String id = "java.method:com.acme.OrderService#save(Order)";
        String qn = "com.acme.OrderService#save(Order)"; // == id suffix → omitted (Rule 2a)
        FlowStep step = new FlowStep(
                1, 1, "java.method:com.acme.Entry#run()", id, "java.method", "save", qn,
                "role.service", "link-1", "calls", Confidence.EXACT, 1.0, "call", "java-source",
                "gen-1", "src/main/java/com/acme/OrderService.java:L8-L8", List.of(), "READ");
        FlowExplanationResult result = new FlowExplanationResult(
                "java.method:com.acme.Entry#run()", "gen-1", GenerationFreshnessState.CURRENT,
                "flow", List.of(step), null, List.of());

        Map<String, Object> payload = (Map<String, Object>) ResponseJson.compact(ExplainFlowTool.toPayload(result));
        Map<String, Object> ref = ((List<Map<String, Object>>) payload.get("steps")).get(0);

        assertThat(ref).as("Rule 2a omits the derivable qualifiedName").doesNotContainKey("qualifiedName");
        assertReconstructs(ref, id, "save", qn, "src/main/java/com/acme/OrderService.java");
    }

    @Test
    @SuppressWarnings("unchecked")
    void diagnosticSourceLocationSurvivesWhileEmptyDetailsAndAffectedIdsAreStripped() {
        // The Diagnostic.sourceLocation is a LEGITIMATE diagnostic field (NOT the droppable ArtifactRef
        // sourceLocation string of Rule 2) — it must SURVIVE. The empty details map and empty
        // affectedArtifactIds list ARE stripped by Rule 1. This guards the distinction the contract
        // harness relies on.
        Diagnostic diagnostic = new Diagnostic(
                "impact.partial", DiagnosticSeverity.WARN, "traversal bounded by depth",
                List.of(), "src/main/java/com/acme/OrderService.java:L42", List.of(),
                "Increase maxDepth or narrow the origin.", "gen-1", "core-runtime", Map.of());
        ImpactResult result = new ImpactResult(
                "java.method:com.acme.OrderDao#persist(Order)", List.of(),
                GenerationFreshnessState.CURRENT, null, List.of(diagnostic));

        Map<String, Object> payload = (Map<String, Object>) ResponseJson.compact(ImpactTool.toPayload(result));
        List<Map<String, Object>> diagnostics = (List<Map<String, Object>>) payload.get("diagnostics");
        Map<String, Object> d = diagnostics.get(0);

        // The legitimate diagnostic sourceLocation STRING survives verbatim.
        assertThat(d).containsEntry("sourceLocation", "src/main/java/com/acme/OrderService.java:L42");
        assertThat(d).containsEntry("code", "impact.partial").containsEntry("severity", "WARN")
                .containsEntry("message", "traversal bounded by depth")
                .containsEntry("recommendedAction", "Increase maxDepth or narrow the origin.");
        // Empty details map + empty affectedArtifactIds list are stripped (Rule 1); no evidence either.
        assertThat(d).doesNotContainKeys("details", "affectedArtifactIds", "evidence");
    }

    @Test
    @SuppressWarnings("unchecked")
    void traceHopRefReconstructsAndDropsArtifactIdAndSourceLocationString() {
        // A single 2-node path with a hop carrying a flat sourceLocation string. The renderer projects
        // each hop into the uniform compact ArtifactRef: id == artifactId, location.path recovers the
        // sourceLocation, and the flat artifactId/sourceLocation STRING keys are gone (Rule 2).
        String hopId = "java.method:com.acme.OrderDao#persist(Order)";
        TraceHop hop = new TraceHop(hopId,
                "src/main/java/com/acme/OrderDao.java:L30-L42", "called_by", "callsite at L30");
        TracePathResult trace = new TracePathResult("FRESH",
                List.of(List.of("java.method:com.acme.OrderService#save(Order)", hopId)),
                List.of(hop), List.of());

        Map<String, Object> payload = (Map<String, Object>) ResponseJson.compact(
                TracePathRenderer.toPayload(trace, null));
        List<Map<String, Object>> hops = (List<Map<String, Object>>) payload.get("hops");
        Map<String, Object> ref = hops.get(0);

        // id == the hop's artifactId; qualifiedName absent (java.method id-suffix ⇒ Rule 2a derivable).
        assertReconstructs(ref, hopId, null,
                "com.acme.OrderDao#persist(Order)", "src/main/java/com/acme/OrderDao.java");
        // Rule 2: NO flat artifactId / sourceLocation STRING key survives on the hop.
        assertThat(ref).doesNotContainKeys("artifactId");
        assertThat(ref.get("sourceLocation")).as("no flat sourceLocation string").isNull();
        // Link metadata survives verbatim.
        assertThat(ref).containsEntry("linkType", "called_by").containsEntry("linkReason", "callsite at L30");
    }

    @Test
    @SuppressWarnings("unchecked")
    void structureRelationshipEvidenceReconstructsToPrimaryLocator() {
        // A relationship carrying one Evidence → DescribeArtifactStructureTool projects it to the compact
        // EvidenceSummary; relationships[0].evidence.primary.path recovers the evidence sourcePath.
        Evidence linkEvidence = new Evidence("java-plugin",
                "src/main/java/com/acme/OrderService.java", 12, 12, null,
                "calls OrderDao.persist", Confidence.INFERRED);
        StructureRelationship rel = new StructureRelationship(Direction.OUTGOING, "calls",
                "java.method:com.acme.OrderDao#persist(Order)", "java.method", "persist",
                Confidence.INFERRED, "outgoing call", linkEvidence);
        ArtifactIdentity identity = new ArtifactIdentity(
                "java.method:com.acme.OrderService#save(Order)", "java.method", "orders", "save",
                "com.acme.OrderService#save(Order)", "saves an order",
                "src/main/java/com/acme/OrderService.java:L5-L20", "java-plugin");
        ArtifactStructure structure = new ArtifactStructure("gen-1", identity,
                List.of(), List.of(rel), List.of(), List.of(), List.of(), List.of(), Confidence.INFERRED);

        Map<String, Object> payload = (Map<String, Object>) ResponseJson.compact(
                DescribeArtifactStructureTool.toPayload(structure));
        List<Map<String, Object>> relationships = (List<Map<String, Object>>) payload.get("relationships");
        Map<String, Object> relMap = relationships.get(0);

        assertThat(relMap).containsEntry("type", "calls")
                .containsEntry("neighborId", "java.method:com.acme.OrderDao#persist(Order)");
        Map<String, Object> evidence = (Map<String, Object>) relMap.get("evidence");
        assertThat(evidence).containsEntry("count", 1).containsEntry("bestConfidence", "INFERRED");
        Map<String, Object> primary = (Map<String, Object>) evidence.get("primary");
        assertThat(primary).containsExactly(
                Map.entry("path", "src/main/java/com/acme/OrderService.java"),
                Map.entry("startLine", 12),
                Map.entry("endLine", 12),
                Map.entry("reason", "calls OrderDao.persist"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void fixContextSubjectAndNeighborReconstructToOriginalIdentity() {
        // The fix-context subject identity round-trips through the uniform compact ArtifactRef; the
        // single caller neighbor's id is the original targetId (uniform field name, not targetId).
        Subject subject = new Subject(
                "java.method:com.acme.OrderService#save(Order)", "save",
                "com.acme.OrderService#save(Order)", "java.method", "java.class:com.acme.OrderService",
                "src/main/java/com/acme/OrderService.java", 5, 20, "EXACT");
        Neighbor caller = new Neighbor("java.method:com.acme.OrderController#create(Order)",
                "java.method", "create", "INFERRED", "exact-member", 1, false);
        NeighborList callers = new NeighborList(List.of(caller), false, 0, null);
        NeighborList callees = new NeighborList(List.of(), false, 0, null);
        FileList empty = new FileList(List.of(), false, 0, null);
        Uncertainty uncertainty = new Uncertainty(1, 0, 0, 0);
        FixContextPacket packet = new FixContextPacket(FixContextPacket.STATUS_OK, subject,
                callers, callees, null, false, empty, empty, uncertainty, null, null,
                FixContextPacket.CrossModule.EMPTY, null, null);

        Map<String, Object> payload = (Map<String, Object>) ResponseJson.compact(
                AssembleFixContextTool.toPayload(packet));

        Map<String, Object> subjectRef = (Map<String, Object>) payload.get("subject");
        // qualifiedName == id-suffix ⇒ omitted (Rule 2a); reconstructs to the original.
        assertReconstructs(subjectRef, subject.id(), "save",
                "com.acme.OrderService#save(Order)", "src/main/java/com/acme/OrderService.java");
        assertThat(subjectRef).doesNotContainKey("qualifiedName");
        assertThat(subjectRef).containsEntry("confidence", "EXACT")
                .containsEntry("containingTypeId", "java.class:com.acme.OrderService");

        Map<String, Object> callersBlock = (Map<String, Object>) payload.get("callers");
        List<Map<String, Object>> neighbors = (List<Map<String, Object>>) callersBlock.get("neighbors");
        Map<String, Object> neighbor = neighbors.get(0);
        // Uniform identity field name: id (NOT targetId) carries the neighbor's targetId.
        assertThat(neighbor).containsEntry("id", "java.method:com.acme.OrderController#create(Order)")
                .containsEntry("name", "create").containsEntry("kind", "java.method")
                .doesNotContainKeys("targetId", "targetName", "targetKind");
    }

    /**
     * Apply the documented reconstruction: artifactId=id, sourceLocation=location.path, and an absent
     * qualifiedName ⇒ id-suffix; then assert the recovered identity equals the expected originals.
     */
    @SuppressWarnings("unchecked")
    private void assertReconstructs(Map<String, Object> ref, String expectedId, String expectedName,
                                    String expectedQualifiedName, String expectedSourceLocation) {
        String id = (String) ref.get("id");
        assertThat(id).isEqualTo(expectedId);
        assertThat(ref.get("name")).isEqualTo(expectedName);

        String artifactId = id; // restored
        assertThat(artifactId).isEqualTo(expectedId);

        Map<String, Object> location = (Map<String, Object>) ref.get("location");
        String sourceLocation = location == null ? null : (String) location.get("path");
        assertThat(sourceLocation).isEqualTo(expectedSourceLocation);

        String qualifiedName = ref.containsKey("qualifiedName")
                ? (String) ref.get("qualifiedName")
                : ArtifactRefFactory.idSuffix(id);
        if (expectedQualifiedName != null) {
            assertThat(qualifiedName).isEqualTo(expectedQualifiedName);
        }
    }
}
