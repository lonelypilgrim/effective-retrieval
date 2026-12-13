package io.effective.retrieval.mcp.tools;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.review.ReviewControls;
import io.effective.retrieval.core.api.model.review.ReviewExecution;
import io.effective.retrieval.core.api.model.review.ReviewPacket;
import io.effective.retrieval.core.api.model.review.ReviewTarget;
import io.effective.retrieval.core.api.model.review.TargetKind;
import io.effective.retrieval.core.api.model.review.VerifierReport;
import io.effective.retrieval.core.runtime.coverage.TestCoverageReadModel;
import io.effective.retrieval.core.api.model.review.Candidate;
import io.effective.retrieval.core.runtime.review.AssembleReviewContextService;
import io.effective.retrieval.core.runtime.review.ReviewContextAssembler;
import io.effective.retrieval.core.runtime.review.ReviewTargetSearch;
import io.effective.retrieval.core.runtime.review.TargetResolver;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.core.runtime.structure.ArtifactStructureService;
import io.effective.retrieval.core.runtime.structure.StructureProviderRegistry;
import io.effective.retrieval.core.api.model.review.ReviewControls;
import io.effective.retrieval.core.api.model.review.ReviewExecution;
import io.effective.retrieval.core.api.model.review.ReviewFragment;
import io.effective.retrieval.core.api.model.review.ReviewPacket;
import io.effective.retrieval.core.api.model.review.ReviewTarget;
import io.effective.retrieval.core.api.model.review.TargetKind;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import static org.junit.jupiter.api.Assertions.assertThrows;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 212 (RC1a, T019): the {@code assemble_review_context} tool payload shape matches the schema, has NO
 * {@code advisory} key (string-level), and stamps {@code serializedByteSize == measured wire bytes}, bounded
 * &le; 262144, with all {@code meta.required} fields present.
 */
class AssembleReviewContextToolTest {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SUBJECT = "java.method:subject";
    private static final String CALLEE = "java.method:callee";

    private static GraphSnapshot graph() {
        Evidence ev = new Evidence("test", "Subject.java", 10, 12, "snippet", "fixture", Confidence.EXACT);
        Artifact subject = new Artifact(SUBJECT, "java.method", "root", "subject", "com.x.subject", "s",
                "subject", "Subject.java:10", Map.of(), "test", "gen", List.of(ev));
        Artifact callee = new Artifact(CALLEE, "java.method", "root", "callee", "com.x.callee", "c",
                "callee", "Callee.java:5", Map.of(), "test", "gen", List.of(ev));
        Link calls = new Link("calls:" + SUBJECT + "->" + CALLEE, SUBJECT, CALLEE, "calls", Confidence.EXACT,
                "fixture", Map.of(), "test", "gen", List.of(ev));
        return new GraphSnapshotStore().build("gen", "gen", List.of(subject, callee), List.of(calls));
    }

    private static ReviewPacket packet() {
        ReviewTargetSearch search = new ReviewTargetSearch() {
            @Override
            public List<Candidate> byName(String name, int cap) {
                return List.of();
            }

            @Override
            public List<Candidate> byPath(String path, int cap) {
                return List.of();
            }
        };
        AssembleReviewContextService service = new AssembleReviewContextService(
                new TargetResolver(search),
                new ReviewContextAssembler(
                        new ArtifactStructureService(new StructureProviderRegistry(List.of())),
                        new TestCoverageReadModel(),
                        new GraphTraversalService()));
        return service.assembleFromSnapshot(graph(), "code-reviewer",
                List.of(new ReviewTarget(SUBJECT, TargetKind.ARTIFACT_ID)), List.of(),
                ReviewControls.defaults(), ReviewExecution.defaults(), null);
    }

    @Test
    void payloadHasTwoZoneEnvelopeWithAllMetaRequiredFields() {
        Map<String, Object> payload = AssembleReviewContextTool.toPayload(packet());
        assertThat(payload).containsOnlyKeys("meta", "deterministic");
        @SuppressWarnings("unchecked")
        Map<String, Object> meta = (Map<String, Object>) payload.get("meta");
        assertThat(meta).containsKeys("tool", "role", "generation", "freshness", "resolvedTargets",
                "unresolvedTargets", "bounds", "truncated", "cursor", "responseConfidence", "diagnostics");
        assertThat(meta.get("tool")).isEqualTo("assemble_review_context");
        assertThat(meta.get("role")).isEqualTo("code-reviewer");
    }

    @Test
    void payloadHasNoAdvisoryKeyAtStringLevel() throws Exception {
        Map<String, Object> payload = AssembleReviewContextTool.toPayload(packet());
        String json = JSON.writeValueAsString(payload);
        assertThat(json).doesNotContain("\"advisory\"");
    }

    @Test
    void serializedByteSizeEqualsMeasuredWireBytesAndIsBounded() {
        ReviewPacket packet = packet();
        int stamped = packet.meta().bounds().serializedByteSize();
        int measured = io.effective.retrieval.core.runtime.review.ReviewPacketWire.serializedWireSize(packet);
        assertThat(stamped).isEqualTo(measured).isPositive()
                .isLessThanOrEqualTo(AssembleReviewContextTool.MAX_RESPONSE_SIZE);
    }

    @Test
    void descriptorReferencesTheSchemaResourceAndIsCliSupported() {
        AssembleReviewContextTool tool = new AssembleReviewContextTool();
        assertThat(tool.name()).isEqualTo("assemble_review_context");
        assertThat(tool.descriptor().inputSchemaRef())
                .isEqualTo("mcp/tools/assemble_review_context.schema.json");
        assertThat(tool.descriptor().outputSchemaRef())
                .isEqualTo("mcp/tools/assemble_review_context.schema.json");
        assertThat(tool.descriptor().cliEquivalentStatus()).isEqualTo("SUPPORTED");
        assertThat(tool.descriptor().maxResponseSize()).isEqualTo(262_144);
    }

    // ===================================================================================================
    // Feature 212 (RC1a) coverage uplift: the tool INPUT-PARSING contract exercised end-to-end through
    // handle(). A capturing facade records the EXACT (role, targets, fragments, controls, execution,
    // cursor, projectRoot) the tool parsed from the raw MCP JSON map, so each parse branch is asserted on
    // observable values — never reflectively. These behaviors are not covered by the toPayload/descriptor
    // tests above (which never invoke handle).
    // ===================================================================================================

    /** Records the parsed arguments the tool forwards; returns a fixed real packet so handle() completes. */
    private static final class CapturingFacade extends McpRetrievalFacade {
        String role;
        List<ReviewTarget> targets;
        List<ReviewFragment> fragments;
        ReviewControls controls;
        ReviewExecution execution;
        String cursor;
        java.nio.file.Path projectRoot;
        java.util.List<io.effective.retrieval.core.api.model.review.ClaimInput> claims;
        int rootOverloadCalls;
        int noRootOverloadCalls;

        CapturingFacade() {
            super(new RetrievalService());
        }

        @Override
        public ReviewPacket assembleReviewContext(String role, List<ReviewTarget> targets,
                List<ReviewFragment> fragments, ReviewControls controls, ReviewExecution execution,
                String cursor, java.nio.file.Path projectRoot,
                java.util.List<io.effective.retrieval.core.api.model.review.ClaimInput> claims) {
            this.role = role;
            this.targets = targets;
            this.fragments = fragments;
            this.controls = controls;
            this.execution = execution;
            this.cursor = cursor;
            this.projectRoot = projectRoot;
            this.claims = claims;
            if (projectRoot == null) {
                this.noRootOverloadCalls++;
            } else {
                this.rootOverloadCalls++;
            }
            return packet();
        }
    }

    private static Map<String, Object> targetMap(String ref, String kind) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("ref", ref);
        m.put("kind", kind);
        return m;
    }

    @Test
    void handleWithoutFacadeThrowsIllegalState() {
        AssembleReviewContextTool tool = new AssembleReviewContextTool();
        IllegalStateException ex = assertThrows(IllegalStateException.class, () -> tool.handle(Map.of()));
        assertThat(ex).hasMessageContaining("requires a retrieval facade");
    }

    @Test
    void handleParsesEachKindTokenToItsTargetKind() {
        CapturingFacade facade = new CapturingFacade();
        AssembleReviewContextTool tool = new AssembleReviewContextTool(facade);
        List<Map<String, Object>> raw = List.of(
                targetMap("java.method:s", "artifactId"),
                targetMap("src/Foo.java", "path"),
                targetMap("Foo", "name"));
        tool.handle(Map.of("role", "code-reviewer", "targets", raw));

        assertThat(facade.targets).extracting(ReviewTarget::ref)
                .containsExactly("java.method:s", "src/Foo.java", "Foo");
        assertThat(facade.targets).extracting(ReviewTarget::kind)
                .containsExactly(TargetKind.ARTIFACT_ID, TargetKind.PATH, TargetKind.NAME);
    }

    @Test
    void handleParsesKindTokenCaseInsensitively() {
        CapturingFacade facade = new CapturingFacade();
        new AssembleReviewContextTool(facade).handle(Map.of("role", "code-reviewer",
                "targets", List.of(targetMap("X", "ARTIFACTID"), targetMap("Y", "Name"))));
        assertThat(facade.targets).extracting(ReviewTarget::kind)
                .containsExactly(TargetKind.ARTIFACT_ID, TargetKind.NAME);
    }

    @Test
    void handleSkipsTargetsWithUnknownKindAndNonMapItems() {
        CapturingFacade facade = new CapturingFacade();
        List<Object> raw = new ArrayList<>();
        raw.add(targetMap("keep", "artifactId"));
        raw.add(targetMap("drop", "module")); // unknown kind token -> skipped
        raw.add("not-a-map"); // non-map entry -> skipped
        raw.add(targetMap("alsoDrop", null)); // missing kind -> skipped
        new AssembleReviewContextTool(facade).handle(Map.of("role", "code-reviewer", "targets", raw));

        assertThat(facade.targets).extracting(ReviewTarget::ref).containsExactly("keep");
    }

    @Test
    void handleWithNonListTargetsYieldsEmptyTargetList() {
        CapturingFacade facade = new CapturingFacade();
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("role", "code-reviewer");
        input.put("targets", "not-a-list");
        new AssembleReviewContextTool(facade).handle(input);
        assertThat(facade.targets).isEmpty();
    }

    @Test
    void handleAppliesControlPartialOverrideRetainingOtherDefaults() {
        CapturingFacade facade = new CapturingFacade();
        // Only maxContextItems supplied; every other control must keep its documented default.
        new AssembleReviewContextTool(facade).handle(Map.of("role", "code-reviewer",
                "targets", List.of(targetMap("java.method:s", "artifactId")),
                "controls", Map.of("maxContextItems", 7)));

        ReviewControls c = facade.controls;
        assertThat(c.maxContextItems()).isEqualTo(7);
        assertThat(c.neighborhoodHops()).isEqualTo(ReviewControls.DEFAULT_NEIGHBORHOOD_HOPS);
        assertThat(c.minConfidence()).isEqualTo(Confidence.INFERRED);
        assertThat(c.maxResponseSize()).isEqualTo(ReviewControls.DEFAULT_MAX_RESPONSE_SIZE);
        assertThat(c.perSectionCap()).isEqualTo(ReviewControls.DEFAULT_PER_SECTION_CAP);
        assertThat(c.include()).isEmpty();
    }

    @Test
    void handleParsesMinConfidenceCaseInsensitivelyAndIncludeList() {
        CapturingFacade facade = new CapturingFacade();
        Map<String, Object> controls = new LinkedHashMap<>();
        controls.put("minConfidence", "heuristic");
        controls.put("include", List.of("coverage", "neighborhood"));
        controls.put("neighborhoodHops", 3);
        new AssembleReviewContextTool(facade).handle(Map.of("role", "code-reviewer",
                "targets", List.of(targetMap("java.method:s", "artifactId")), "controls", controls));

        assertThat(facade.controls.minConfidence()).isEqualTo(Confidence.HEURISTIC);
        assertThat(facade.controls.include()).containsExactly("coverage", "neighborhood");
        assertThat(facade.controls.neighborhoodHops()).isEqualTo(3);
    }

    @Test
    void handleFallsBackToInferredForUnknownMinConfidenceAndIgnoresUnknownControlKeys() {
        CapturingFacade facade = new CapturingFacade();
        Map<String, Object> controls = new LinkedHashMap<>();
        controls.put("minConfidence", "definitely-not-a-rank");
        controls.put("totallyUnknownKey", "ignored");
        new AssembleReviewContextTool(facade).handle(Map.of("role", "code-reviewer",
                "targets", List.of(targetMap("java.method:s", "artifactId")), "controls", controls));

        assertThat(facade.controls.minConfidence()).isEqualTo(Confidence.INFERRED);
        // The unknown key changes nothing: the rest of the controls are still the documented defaults.
        assertThat(facade.controls.maxContextItems())
                .isEqualTo(ReviewControls.DEFAULT_MAX_CONTEXT_ITEMS);
    }

    @Test
    void handleParsesIntControlSuppliedAsNumericString() {
        CapturingFacade facade = new CapturingFacade();
        new AssembleReviewContextTool(facade).handle(Map.of("role", "code-reviewer",
                "targets", List.of(targetMap("java.method:s", "artifactId")),
                "controls", Map.of("maxResponseSize", "65536")));
        assertThat(facade.controls.maxResponseSize()).isEqualTo(65536);
    }

    @Test
    void handleFallsBackForNonNumericIntControl() {
        CapturingFacade facade = new CapturingFacade();
        new AssembleReviewContextTool(facade).handle(Map.of("role", "code-reviewer",
                "targets", List.of(targetMap("java.method:s", "artifactId")),
                "controls", Map.of("maxResponseSize", "not-a-number")));
        assertThat(facade.controls.maxResponseSize())
                .isEqualTo(ReviewControls.DEFAULT_MAX_RESPONSE_SIZE);
    }

    @Test
    void handleWithNonMapControlsUsesAllDefaults() {
        CapturingFacade facade = new CapturingFacade();
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("role", "code-reviewer");
        input.put("targets", List.of(targetMap("java.method:s", "artifactId")));
        input.put("controls", "not-a-map");
        new AssembleReviewContextTool(facade).handle(input);
        assertThat(facade.controls.maxContextItems())
                .isEqualTo(ReviewControls.DEFAULT_MAX_CONTEXT_ITEMS);
        assertThat(facade.controls.perSectionCap()).isEqualTo(ReviewControls.DEFAULT_PER_SECTION_CAP);
    }

    @Test
    void handleParsesAdvisoryExecutionModeBackendAndDimensions() {
        CapturingFacade facade = new CapturingFacade();
        Map<String, Object> execution = new LinkedHashMap<>();
        execution.put("mode", "advisory");
        execution.put("backend", "local");
        execution.put("dimensions", List.of("correctness", "security"));
        new AssembleReviewContextTool(facade).handle(Map.of("role", "code-reviewer",
                "targets", List.of(targetMap("java.method:s", "artifactId")), "execution", execution));

        assertThat(facade.execution.mode()).isEqualTo(ReviewExecution.MODE_ADVISORY);
        assertThat(facade.execution.backend()).isEqualTo("local");
        assertThat(facade.execution.dimensions()).containsExactly("correctness", "security");
    }

    @Test
    void handleParsesExecutionPolicyAndPassesItToTheFacade() {
        CapturingFacade facade = new CapturingFacade();
        Map<String, Object> execution = new LinkedHashMap<>();
        execution.put("mode", "advisory");
        execution.put("policy", "reject");
        new AssembleReviewContextTool(facade).handle(Map.of("role", "code-reviewer",
                "targets", List.of(targetMap("java.method:s", "artifactId")), "execution", execution));

        // Regression: the schema advertises execution.policy; the tool MUST forward it so the
        // cited-ID verifier can reject any-unresolved comments (not silently default to annotate).
        assertThat(facade.execution.policy()).isEqualTo(VerifierReport.POLICY_REJECT);
    }

    @Test
    void handleWithoutExecutionPolicyDefaultsToReject() {
        // Feature 240: the advisory default verifier policy is now reject (was annotate-and-downgrade).
        CapturingFacade facade = new CapturingFacade();
        Map<String, Object> execution = new LinkedHashMap<>();
        execution.put("mode", "advisory");
        new AssembleReviewContextTool(facade).handle(Map.of("role", "code-reviewer",
                "targets", List.of(targetMap("java.method:s", "artifactId")), "execution", execution));

        assertThat(facade.execution.policy()).isEqualTo(VerifierReport.POLICY_REJECT);
    }

    @Test
    void handleWithExplicitAnnotatePolicyIsPreserved() {
        CapturingFacade facade = new CapturingFacade();
        Map<String, Object> execution = new LinkedHashMap<>();
        execution.put("mode", "advisory");
        execution.put("policy", "annotate-and-downgrade");
        new AssembleReviewContextTool(facade).handle(Map.of("role", "code-reviewer",
                "targets", List.of(targetMap("java.method:s", "artifactId")), "execution", execution));

        assertThat(facade.execution.policy()).isEqualTo(VerifierReport.POLICY_ANNOTATE);
    }

    @Test
    void handleWithNonMapExecutionUsesPacketOnlyDefaults() {
        CapturingFacade facade = new CapturingFacade();
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("role", "code-reviewer");
        input.put("targets", List.of(targetMap("java.method:s", "artifactId")));
        input.put("execution", List.of("wrong-shape"));
        new AssembleReviewContextTool(facade).handle(input);
        assertThat(facade.execution.mode()).isEqualTo(ReviewExecution.MODE_PACKET_ONLY);
        assertThat(facade.execution.dimensions()).isEmpty();
    }

    @Test
    void handleParsesFragmentsListWithExactFieldValues() {
        CapturingFacade facade = new CapturingFacade();
        Map<String, Object> frag = new LinkedHashMap<>();
        frag.put("fragmentId", "f1");
        frag.put("type", "source");
        frag.put("mapsTo", "java.method:s");
        frag.put("path", "Subject.java");
        frag.put("lines", "20-30");
        frag.put("language", "java");
        frag.put("text", "void s() {}");
        new AssembleReviewContextTool(facade).handle(Map.of("role", "code-reviewer",
                "targets", List.of(targetMap("java.method:s", "artifactId")), "fragments", List.of(frag)));

        assertThat(facade.fragments).hasSize(1);
        ReviewFragment f = facade.fragments.get(0);
        assertThat(f.fragmentId()).isEqualTo("f1");
        assertThat(f.type()).isEqualTo("source");
        assertThat(f.mapsTo()).isEqualTo("java.method:s");
        assertThat(f.path()).isEqualTo("Subject.java");
        assertThat(f.lines()).isEqualTo("20-30");
        assertThat(f.language()).isEqualTo("java");
        assertThat(f.text()).isEqualTo("void s() {}");
    }

    @Test
    void handleWithNonListFragmentsYieldsEmptyFragmentList() {
        CapturingFacade facade = new CapturingFacade();
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("role", "code-reviewer");
        input.put("targets", List.of(targetMap("java.method:s", "artifactId")));
        input.put("fragments", "not-a-list");
        new AssembleReviewContextTool(facade).handle(input);
        assertThat(facade.fragments).isEmpty();
    }

    @Test
    void handleMissingRoleParsesToEmptyStringAndUsesNoRootOverload() {
        CapturingFacade facade = new CapturingFacade();
        new AssembleReviewContextTool(facade).handle(
                Map.of("targets", List.of(targetMap("java.method:s", "artifactId"))));
        assertThat(facade.role).isEmpty();
        assertThat(facade.cursor).isNull();
        assertThat(facade.noRootOverloadCalls).isEqualTo(1);
        assertThat(facade.rootOverloadCalls).isZero();
        assertThat(facade.projectRoot).isNull();
    }

    @Test
    void handleBlankRoleParsesToEmptyString() {
        CapturingFacade facade = new CapturingFacade();
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("role", "   ");
        input.put("targets", List.of(targetMap("java.method:s", "artifactId")));
        new AssembleReviewContextTool(facade).handle(input);
        assertThat(facade.role).isEmpty();
    }

    @Test
    void handleTrimsRoleAndPassesCursorThrough() {
        CapturingFacade facade = new CapturingFacade();
        new AssembleReviewContextTool(facade).handle(Map.of("role", "  code-reviewer  ",
                "targets", List.of(targetMap("java.method:s", "artifactId")),
                "cursor", "review:truncated"));
        assertThat(facade.role).isEqualTo("code-reviewer");
        assertThat(facade.cursor).isEqualTo("review:truncated");
    }

    @Test
    void handleWithProjectRootUsesRootOverloadWithNormalizedPath() {
        CapturingFacade facade = new CapturingFacade();
        new AssembleReviewContextTool(facade).handle(Map.of("role", "code-reviewer",
                "targets", List.of(targetMap("java.method:s", "artifactId")),
                "projectRoot", "/tmp/some/root"));
        assertThat(facade.rootOverloadCalls).isEqualTo(1);
        assertThat(facade.projectRoot).isEqualTo(java.nio.file.Path.of("/tmp/some/root"));
    }

    @Test
    void handleReturnsTheCanonicalTwoZoneWirePayloadFromTheParsedRequest() {
        CapturingFacade facade = new CapturingFacade();
        Map<String, Object> payload = new AssembleReviewContextTool(facade).handle(Map.of(
                "role", "code-reviewer",
                "targets", List.of(targetMap("java.method:s", "artifactId"))));
        // handle() projects the returned packet through the ONE canonical wire — two zones, no advisory.
        assertThat(payload).containsOnlyKeys("meta", "deterministic");
    }

    @Test
    void handleWithNullInputResolvesToEmptyRequest() {
        CapturingFacade facade = new CapturingFacade();
        new AssembleReviewContextTool(facade).handle(null);
        assertThat(facade.role).isEmpty();
        assertThat(facade.targets).isEmpty();
        assertThat(facade.fragments).isEmpty();
        assertThat(facade.cursor).isNull();
    }

    @Test
    void handleParsesIntControlSuppliedAsFloatingPointNumberViaIntValue() {
        CapturingFacade facade = new CapturingFacade();
        // A JSON number deserialized as a Double must be coerced via Number.intValue() (truncating).
        new AssembleReviewContextTool(facade).handle(Map.of("role", "code-reviewer",
                "targets", List.of(targetMap("java.method:s", "artifactId")),
                "controls", Map.of("neighborhoodHops", 2.0)));
        assertThat(facade.controls.neighborhoodHops()).isEqualTo(2);
    }

    @Test
    void handleParsesIntControlSuppliedAsLongViaIntValue() {
        CapturingFacade facade = new CapturingFacade();
        new AssembleReviewContextTool(facade).handle(Map.of("role", "code-reviewer",
                "targets", List.of(targetMap("java.method:s", "artifactId")),
                "controls", Map.of("maxContextItems", 9L)));
        assertThat(facade.controls.maxContextItems()).isEqualTo(9);
    }

    @Test
    void handleParsesMinConfidenceSuppliedWithSurroundingWhitespace() {
        CapturingFacade facade = new CapturingFacade();
        new AssembleReviewContextTool(facade).handle(Map.of("role", "code-reviewer",
                "targets", List.of(targetMap("java.method:s", "artifactId")),
                "controls", Map.of("minConfidence", "  EXACT  ")));
        assertThat(facade.controls.minConfidence()).isEqualTo(Confidence.EXACT);
    }

    @Test
    void handleTargetWithNullRefKeepsKindAndEmptyRef() {
        CapturingFacade facade = new CapturingFacade();
        Map<String, Object> t = new LinkedHashMap<>();
        t.put("kind", "name"); // ref omitted entirely
        new AssembleReviewContextTool(facade).handle(Map.of("role", "code-reviewer",
                "targets", List.of(t)));
        assertThat(facade.targets).hasSize(1);
        assertThat(facade.targets.get(0).ref()).isEmpty();
        assertThat(facade.targets.get(0).kind()).isEqualTo(TargetKind.NAME);
    }

    @Test
    void handleFragmentWithOmittedFieldsBecomesEmptyStrings() {
        CapturingFacade facade = new CapturingFacade();
        Map<String, Object> frag = new LinkedHashMap<>();
        frag.put("fragmentId", "only-id"); // every other field omitted
        new AssembleReviewContextTool(facade).handle(Map.of("role", "code-reviewer",
                "targets", List.of(targetMap("java.method:s", "artifactId")), "fragments", List.of(frag)));
        ReviewFragment f = facade.fragments.get(0);
        assertThat(f.fragmentId()).isEqualTo("only-id");
        assertThat(f.type()).isEmpty();
        assertThat(f.mapsTo()).isEmpty();
        assertThat(f.path()).isEmpty();
        assertThat(f.lines()).isEmpty();
        assertThat(f.language()).isEmpty();
        assertThat(f.text()).isEmpty();
    }

    @Test
    void handleSkipsNonMapFragmentEntriesButKeepsValidOnes() {
        CapturingFacade facade = new CapturingFacade();
        List<Object> frags = new ArrayList<>();
        frags.add("not-a-map");
        Map<String, Object> good = new LinkedHashMap<>();
        good.put("fragmentId", "keep");
        frags.add(good);
        new AssembleReviewContextTool(facade).handle(Map.of("role", "code-reviewer",
                "targets", List.of(targetMap("java.method:s", "artifactId")), "fragments", frags));
        assertThat(facade.fragments).extracting(ReviewFragment::fragmentId).containsExactly("keep");
    }

    @Test
    void handleExecutionDimensionsStringifyNonStringEntries() {
        CapturingFacade facade = new CapturingFacade();
        Map<String, Object> execution = new LinkedHashMap<>();
        execution.put("mode", "advisory");
        execution.put("dimensions", List.of("correctness", 42)); // 42 -> String.valueOf
        new AssembleReviewContextTool(facade).handle(Map.of("role", "code-reviewer",
                "targets", List.of(targetMap("java.method:s", "artifactId")), "execution", execution));
        assertThat(facade.execution.dimensions()).containsExactly("correctness", "42");
    }

    @Test
    void handleBlankProjectRootUsesNoRootOverload() {
        CapturingFacade facade = new CapturingFacade();
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("role", "code-reviewer");
        input.put("targets", List.of(targetMap("java.method:s", "artifactId")));
        input.put("projectRoot", "   "); // blank -> string() returns "" -> isBlank() -> no-root path
        new AssembleReviewContextTool(facade).handle(input);
        assertThat(facade.noRootOverloadCalls).isEqualTo(1);
        assertThat(facade.rootOverloadCalls).isZero();
        assertThat(facade.projectRoot).isNull();
    }

    @Test
    void handlePreservesOrderOfValidTargetsAroundInvalidOnes() {
        CapturingFacade facade = new CapturingFacade();
        List<Object> raw = new ArrayList<>();
        raw.add(targetMap("first", "artifactId"));
        raw.add(targetMap("bad", "nonsense"));
        raw.add(targetMap("second", "name"));
        new AssembleReviewContextTool(facade).handle(Map.of("role", "code-reviewer", "targets", raw));
        assertThat(facade.targets).extracting(ReviewTarget::ref).containsExactly("first", "second");
    }

    @Test
    void descriptorCarriesExactDescriptionTimeoutClassAndDocumentationRefs() {
        AssembleReviewContextTool tool = new AssembleReviewContextTool();
        assertThat(tool.descriptor().name()).isEqualTo("assemble_review_context");
        assertThat(tool.descriptor().timeoutClass()).isEqualTo("FAST");
        assertThat(tool.descriptor().requiredCapabilities()).isEmpty();
        assertThat(tool.descriptor().documentationRefs())
                .containsExactly("review-context", "mcp-bounded-response");
        assertThat(tool.descriptor().mcpOnlyReason()).isEmpty();
        assertThat(tool.descriptor().description())
                .contains("review packet")
                .contains("code-reviewer")
                .contains("test-reviewer");
    }

    @Test
    void manualProseDescribesPacketOnlyModeAndAdvisoryDegradation() {
        // The lossless MANUAL prose is the get_tool_docs source of truth; assert its load-bearing claims.
        assertThat(AssembleReviewContextTool.MANUAL)
                .contains("role=code-reviewer")
                .contains("NO network, NO model")
                // Feature 216: advisory now RUNS when an enabled executor is configured; degrades otherwise.
                .contains("execution.mode=advisory runs an OFF-BY-DEFAULT local-LLM executor")
                .contains("NEVER mutates the deterministic zone")
                .contains("verified against the graph")
                .contains("role.not_available")
                .contains("no silent drops");
    }

    @Test
    void handleParsesStructuredClaimsAndPassesThemToTheFacade() {
        CapturingFacade facade = new CapturingFacade();
        AssembleReviewContextTool tool = new AssembleReviewContextTool(facade);
        tool.handle(Map.of(
                "role", "architecture-reviewer",
                "targets", List.of(targetMap("java.class:A", "artifactId")),
                "claims", List.of(
                        Map.of("type", "no-cycle", "subject", Map.of("ref", "java.class:A")),
                        Map.of("type", "depends-only-on",
                                "subject", Map.of("ref", "java.class:A", "kind", "artifactId"),
                                "value", "api"))));
        assertThat(facade.claims).hasSize(2);
        assertThat(facade.claims.get(0).type())
                .isEqualTo(io.effective.retrieval.core.api.model.review.ClaimType.NO_CYCLE);
        assertThat(facade.claims.get(1).type())
                .isEqualTo(io.effective.retrieval.core.api.model.review.ClaimType.DEPENDS_ONLY_ON);
        assertThat(facade.claims.get(1).value()).isEqualTo("api");
        assertThat(facade.claims.get(1).subject().ref()).isEqualTo("java.class:A");
    }

    @Test
    void handleSkipsClaimsWithUnknownTypeOrBlankSubject() {
        CapturingFacade facade = new CapturingFacade();
        AssembleReviewContextTool tool = new AssembleReviewContextTool(facade);
        tool.handle(Map.of(
                "role", "architecture-reviewer",
                "targets", List.of(targetMap("java.class:A", "artifactId")),
                "claims", List.of(
                        Map.of("type", "bogus-claim", "subject", Map.of("ref", "java.class:A")),
                        Map.of("type", "no-cycle", "subject", Map.of("ref", "")),
                        Map.of("type", "no-cycle", "subject", Map.of("ref", "java.class:B")))));
        assertThat(facade.claims).hasSize(1); // only the valid one survives
        assertThat(facade.claims.get(0).subject().ref()).isEqualTo("java.class:B");
    }

    @Test
    void handleWithNoClaimsKeyYieldsEmptyClaimList() {
        CapturingFacade facade = new CapturingFacade();
        AssembleReviewContextTool tool = new AssembleReviewContextTool(facade);
        tool.handle(Map.of("role", "architecture-reviewer",
                "targets", List.of(targetMap("java.class:A", "artifactId"))));
        assertThat(facade.claims).isEmpty();
    }

    @Test
    void servedSchemaDescriptionIsHonestAboutImplementedRoles() throws Exception {
        // Honesty (feature 214): the served schema MUST state all THREE roles are implemented (architecture-
        // reviewer = facts; claimChecks RC2b), only an unrecognized role blocks, and MUST NOT carry the stale
        // RC1a/RC1b scope phrasings.
        String schema;
        try (java.io.InputStream in = getClass().getClassLoader()
                .getResourceAsStream("mcp/tools/assemble_review_context.schema.json")) {
            schema = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        assertThat(schema).contains("reviewer");
        assertThat(schema).contains("Implements role=code-reviewer, role=test-reviewer, and role=architecture-reviewer");
        assertThat(schema).contains("an unrecognized role returns a role.not_available diagnostic");
        assertThat(schema).contains("architecture-reviewer role adds");
        // Feature 215: claimChecks is now implemented (not RC2b-pending).
        assertThat(schema).contains("deterministic claimChecks that fact-check");
        assertThat(schema).contains("\"claims\""); // additive input
        // Feature 216: advisory execution documented + additive advisory output; no longer "RESERVED".
        assertThat(schema).contains("execution.mode=advisory");
        assertThat(schema).contains("\"advisory\""); // additive output
        assertThat(schema).doesNotContain("advisory zone is RESERVED for a later feature");
        // Stale scope claims (any direction) must be GONE.
        assertThat(schema).doesNotContain("code-reviewer ONLY");
        assertThat(schema).doesNotContain("uncoveredCallees is RESERVED and always empty in RC1a");
        assertThat(schema).doesNotContain("role=architecture-reviewer (RC2) returns a role.not_available");
        assertThat(schema).doesNotContain("claimChecks of designDoc claims land in RC2b");
    }
}
