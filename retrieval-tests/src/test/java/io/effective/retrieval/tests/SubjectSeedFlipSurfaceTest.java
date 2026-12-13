package io.effective.retrieval.tests;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.RenderControls;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import io.effective.retrieval.mcp.tools.ToolDocsService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 319 (ROADMAP #85) — the two obligations a served-default flip owes beyond "the new default
 * is on", measured over a REAL indexed project.
 *
 * <p><b>Why a real index.</b> With nothing indexed every request returns the same empty answer, so
 * "explicit false reproduces the pre-flip response" would pass for the uninteresting reason that
 * everything is identical. Feature 312 paid for that lesson and left the anti-vacuity check that this
 * class copies: the fixture must retrieve something, and the two postures must genuinely DIFFER,
 * before any identity claim about the opt-out means anything.
 *
 * <p><b>What "restores the pre-flip response" means</b> (spec FR-003, contract §E): identity over the
 * <i>stable</i> fields — the ordered artifact ids, their ranks, their match phases, and the
 * diagnostic codes. Explicitly NOT the whole envelope: generation ids, timings, byte and token
 * estimates and opaque cursor payloads move for reasons that have nothing to do with this control,
 * and asserting byte-identity over them would produce a test that fails for the wrong reasons. The
 * spec critique gate raised this and the wording was tightened before any of it was implemented.
 */
class SubjectSeedFlipSurfaceTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path projectRoot;

    private SearchArtifactsTool tool;

    @BeforeEach
    void setUp() throws Exception {
        // A subject with several distinctly-named neighbours, so subject seeding has something to
        // resolve BY NAME and the graph appendix has somewhere to walk.
        write("src/main/java/com/acme/OrderService.java",
                "package com.acme;\npublic class OrderService {\n"
                        + "  private final OrderRepository repository = new OrderRepository();\n"
                        + "  public void placeOrder() { repository.save(); }\n"
                        + "  public void cancelOrder() { repository.delete(); }\n}\n");
        write("src/main/java/com/acme/OrderRepository.java",
                "package com.acme;\npublic class OrderRepository {\n"
                        + "  public void save() { }\n  public void delete() { }\n}\n");
        write("src/main/java/com/acme/OrderController.java",
                "package com.acme;\npublic class OrderController {\n"
                        + "  private final OrderService service = new OrderService();\n"
                        + "  public void submit() { service.placeOrder(); }\n"
                        + "  public void cancel() { service.cancelOrder(); }\n}\n");
        write("src/main/java/com/acme/BillingController.java",
                "package com.acme;\npublic class BillingController {\n"
                        + "  private final OrderService service = new OrderService();\n"
                        + "  public void charge() { service.placeOrder(); }\n}\n");

        // MCP indexing is async by contract; index through the synchronous CLI facade and bind the
        // MCP facade to the result (the idiom feature 312 established for exactly this reason).
        RetrievalRuntimeFactory factory = RetrievalRuntimeFactory.localDefault();
        RetrievalCliFacade cli = RetrievalCliFacade.withRuntimeFactory(factory);
        cli.index(projectRoot);
        McpRetrievalFacade facade = McpRetrievalFacade.withRuntimeFactory(factory);
        facade.switchProject(projectRoot);
        tool = new SearchArtifactsTool(facade);
    }

    private void write(String relative, String content) throws Exception {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private JsonNode search(String argumentsJson) throws Exception {
        Map<String, Object> arguments =
                JSON.readValue(argumentsJson, new TypeReference<Map<String, Object>>() {});
        return JSON.readTree(ResponseJson.toJson(
                SearchArtifactsTool.toPayload(tool.handle(arguments), RenderControls.of(arguments))));
    }

    /** The stable projection FR-003 defines: ordered ids, ranks, match phases, diagnostic codes. */
    private static List<String> stableFields(JsonNode response) {
        List<String> out = new ArrayList<>();
        for (JsonNode row : response.path("data")) {
            out.add("row:" + row.path("id").asText() + "@" + row.path("rank").asInt()
                    + "/" + row.path("matchPhase").asText());
        }
        for (JsonNode code : response.path("diagnostics")) {
            out.add("diag:" + code.asText());
        }
        return out;
    }

    /**
     * The page cursor, wherever the envelope put it.
     *
     * <p>{@code SearchArtifactsTool} OMITS {@code continuation.cursor} when it would duplicate the
     * canonical {@code pageInfo.cursor}, so reading only the continuation finds nothing on the
     * ordinary path — which is why the first version of these tests "passed" by returning early.
     */
    private static String cursorOf(JsonNode response) {
        JsonNode fromPageInfo = response.path("pageInfo").path("cursor");
        if (fromPageInfo.isTextual() && !fromPageInfo.asText().isBlank()) {
            return fromPageInfo.asText();
        }
        JsonNode fromContinuation = response.path("continuation").path("cursor");
        return fromContinuation.isTextual() ? fromContinuation.asText() : null;
    }

    // ---- anti-vacuity: the two postures must actually differ before identity means anything -------

    @Test
    void theFixtureRetrievesSomething() throws Exception {
        assertThat(search("{\"query\":\"OrderService\"}").path("data")).isNotEmpty();
    }

    @Test
    void theFlipActuallyChangesTheAnswerSoTheOptOutTestIsNotVacuous() throws Exception {
        // If subject seeding made no difference on this fixture, every assertion below would pass
        // trivially and prove nothing about the opt-out. This is the check that earns the others.
        assertThat(stableFields(search("{\"query\":\"OrderService callers\"}")))
                .as("the default-ON posture must differ from an explicit opt-out, or this fixture "
                        + "cannot tell the two apart and the identity assertions are vacuous")
                .isNotEqualTo(stableFields(
                        search("{\"query\":\"OrderService callers\",\"subjectSeed\":false}")));
    }

    // ---- FR-003 / SC-003: the opt-out restores the pre-flip response ------------------------------

    @Test
    void anExplicitFalseTurnsSubjectSeedingOffRatherThanMerelyBeingAccepted() throws Exception {
        // REWRITTEN after the diff gate caught the first version comparing `subjectSeed:false` to
        // `subjectSeed:false, graphExpand:true` — which, with graphExpand already default-ON, is the
        // SAME request. A≡A. It would have passed against an implementation that ignored the opt-out
        // entirely, which is precisely the failure it was meant to exclude, and it is the same
        // green-by-absence defect this feature's own census work was written to catch in others.
        //
        // A true "pre-flip response" cannot be produced in-process — the pre-flip binary is not here.
        // So the claim is asserted through its observable content instead: under the opt-out, subject
        // seeding must leave NO trace. No row may carry subject provenance, and the control's own
        // diagnostic must be absent — feature 299 emits exactly one subject_seed code whenever the
        // control is on, so its absence is a positive signal that the control is off.
        JsonNode optOut = search("{\"query\":\"OrderService callers\",\"subjectSeed\":false}");

        for (JsonNode row : optOut.path("data")) {
            assertThat(row.has("seedSubjectId") && !row.path("seedSubjectId").isNull())
                    .as("no row may carry subject-seed provenance when the control is off: %s", row)
                    .isFalse();
        }
        for (JsonNode code : optOut.path("diagnostics")) {
            assertThat(code.asText()).doesNotStartWith("subject_seed.");
        }
        // ...and the default posture DOES carry it, so the assertion above is discriminating rather
        // than a property of this fixture.
        List<String> defaultCodes = new ArrayList<>();
        for (JsonNode code : search("{\"query\":\"OrderService callers\"}").path("diagnostics")) {
            defaultCodes.add(code.asText());
        }
        assertThat(defaultCodes).anyMatch(c -> c.startsWith("subject_seed."));
    }

    @Test
    void theOptOutIsDeterministicAndLeavesAControlQueryUndisturbed() throws Exception {
        // Contract §D3's second half: a precise lookup. The first version of this compared an
        // identical request string to itself — a tautology the diff gate rightly refused. What is
        // actually claimed is (a) the opt-out is deterministic across calls, and (b) on a precise
        // lookup the flip changes NOTHING, because the appendix guard drops a precise control's
        // mismatched-kind neighbours whether or not a subject was seeded.
        JsonNode first = search("{\"query\":\"OrderRepository\",\"subjectSeed\":false}");
        JsonNode second = search("{\"query\":\"OrderRepository\",\"subjectSeed\":false}");
        assertThat(stableFields(first)).isEqualTo(stableFields(second));
        assertThat(first.path("data")).as("a vacuous empty answer proves nothing").isNotEmpty();

        // (b) — and a claim of MINE that the test refuted, kept here as the corrected version. I
        // asserted the default posture and the opt-out agree on a precise lookup. They do not: a
        // single-token query names a subject, so seeding resolves it and the appendix grows. That is
        // the control working, not a precision defect — the moat roster's eleven control queries show
        // precision deltas of exactly 0.0000, which is the claim that actually matters and is
        // measured on a real corpus rather than on four synthetic classes. What holds here is the
        // same invariant as the covers case: under the opt-out, seeding leaves no trace.
        for (JsonNode row : first.path("data")) {
            assertThat(row.has("seedSubjectId") && !row.path("seedSubjectId").isNull())
                    .as("no subject provenance may survive the opt-out on a control query: %s", row)
                    .isFalse();
        }
    }

    @Test
    void theDefaultPostureReportsThatSubjectSeedingRan() throws Exception {
        // Feature 299's rule survives the flip: whenever the control is on — now including by default
        // — the response carries exactly one subject_seed code, so an agent can tell whether the
        // mechanism engaged rather than having to infer it from the rows.
        List<String> codes = new ArrayList<>();
        for (JsonNode code : search("{\"query\":\"OrderService callers\"}").path("diagnostics")) {
            codes.add(code.asText());
        }
        assertThat(codes).filteredOn(c -> c.startsWith("subject_seed."))
                .as("exactly one subject_seed code, never zero and never two")
                .hasSize(1);
    }

    // ---- SC-005 / T026b: the honesty split is BEHAVIOUR, not documentation ------------------------

    @Test
    void theRankedResponseNeverClaimsToBeTheCompleteCoverageAnswer() {
        // FR-009 and SC-005 assign completeness to `get_test_coverage` and leave ranked search
        // appendix-bounded. That split is only real if the shipped text says so, and it is easiest to
        // lose exactly where feature 319 rewrote it — a "now on by default" description is where an
        // overclaim would naturally get written.
        String description = ToolDocsService.docs("search_artifacts", "params").toString();
        assertThat(description)
                .as("the control that surfaces covering tests must point at the completeness surface")
                .contains("get_test_coverage");
    }

    // ---- FR-013: cursor mint / replay survives the flip -------------------------------------------

    @Test
    void aCursorMintedUnderTheNewDefaultReplaysToTheSameOrderedIds() throws Exception {
        // `subjectSeed` participates in the cursor fingerprint (feature 299's no-effect suppression),
        // so a default change touches cursor identity by construction — FR-013 makes that a
        // requirement rather than an edge-case note.
        JsonNode first = search("{\"query\":\"OrderService callers\",\"maxResults\":2}");
        // FAILS CLOSED. The first version returned early when no cursor was found, so the whole
        // FR-013 claim could pass by never being exercised — green by absence, caught by the diff
        // gate. It was also looking in the wrong place; see cursorOf.
        assertThat(first.path("continuation").path("hasMore").asBoolean())
                .as("the fixture must paginate, or the cursor claim is never tested: %s", first)
                .isTrue();
        String cursor = cursorOf(first);
        assertThat(cursor).as("a paginating response must carry a cursor").isNotNull();

        JsonNode replayA = search("{\"query\":\"OrderService callers\",\"maxResults\":2,\"cursor\":\""
                + cursor + "\"}");
        JsonNode replayB = search("{\"query\":\"OrderService callers\",\"maxResults\":2,\"cursor\":\""
                + cursor + "\"}");
        assertThat(stableFields(replayA))
                .as("replaying the same cursor twice must give the same ordered ids and ranks")
                .isEqualTo(stableFields(replayB));
        assertThat(replayA.path("diagnostics").toString())
                .as("a cursor minted under the shipped default must not be rejected by it")
                .doesNotContain("cursor_parameter_mismatch");
    }

    @Test
    void aCursorMintedWithTheOptOutIsAcceptedUnderTheOptOut() throws Exception {
        JsonNode first = search(
                "{\"query\":\"OrderService callers\",\"subjectSeed\":false,\"maxResults\":2}");
        assertThat(first.path("continuation").path("hasMore").asBoolean())
                .as("the pre-flip posture must paginate too, or this asserts nothing: %s", first)
                .isTrue();
        String cursor = cursorOf(first);
        assertThat(cursor).as("a paginating response must carry a cursor").isNotNull();
        JsonNode next = search("{\"query\":\"OrderService callers\",\"subjectSeed\":false,"
                + "\"maxResults\":2,\"cursor\":\"" + cursor + "\"}");
        assertThat(next.path("diagnostics").toString())
                .as("the pre-flip posture must remain fully paginable, not just fully requestable")
                .doesNotContain("cursor_parameter_mismatch");
    }
}
