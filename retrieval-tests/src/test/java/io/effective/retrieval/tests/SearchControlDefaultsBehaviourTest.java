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
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 312 (FR-003, FR-005, FR-007, FR-009, SC-004) — the ADVERTISED defaults are checked against
 * what the server actually does, over a REAL indexed project.
 *
 * <p>Why a real index and not the schema-only fixtures in {@code retrieval-mcp}: with nothing indexed
 * every request returns the same empty answer, so "omitting the parameter behaves like its declared
 * default" would pass for the uninteresting reason that <i>everything</i> behaves the same. That is
 * precisely the vacuous-oracle failure features 310 and 311 both paid for. Here the project contains
 * real artifacts and links, so identical responses mean something.
 *
 * <p>The claim under test is the one FR-003 actually makes: <b>omitting a parameter behaves exactly
 * as its advertised default says it does.</b> {@code roleDemote} is the row that matters — it is the
 * only default-ON member of the family, so it is the only one where a copy-paste declaration would
 * have been a lie, and the only one that would silently flip behaviour if a host layer ever started
 * applying schema defaults to absent parameters (research D6a).
 */
class SearchControlDefaultsBehaviourTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path projectRoot;

    private SearchArtifactsTool tool;

    @BeforeEach
    void setUp() throws Exception {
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
                        + "  public void submit() { service.placeOrder(); }\n}\n");

        // MCP indexing is ASYNC by contract (feature 035) — calling facade.indexProject here returns
        // immediately with index.indexing_in_progress and every subsequent search sees an EMPTY index.
        // Index through the CLI facade, which is synchronous, then BIND the MCP facade to the result.
        // (Found by theFixtureIndexIsNotEmpty: without that anti-vacuity check the four assertions
        // below all passed against zero results, which is exactly the vacuous oracle this feature's
        // spec was written to forbid.)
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

    /**
     * Invokes the tool the way the server does — through its own argument map — so the per-parameter
     * fallbacks that ACTUALLY define each default (e.g. {@code bool(values, "roleDemote", true)}) are
     * the thing under test, not a hand-built RetrievalControls that would bypass them entirely.
     */
    private String search(String argumentsJson) throws Exception {
        Map<String, Object> arguments =
                JSON.readValue(argumentsJson, new TypeReference<Map<String, Object>>() {});
        return ResponseJson.toJson(
                SearchArtifactsTool.toPayload(tool.handle(arguments), RenderControls.of(arguments)));
    }

    /** The index really has content — without this every assertion below is vacuous. */
    @Test
    void theFixtureIndexIsNotEmpty() throws Exception {
        String response = search("{\"query\":\"OrderService\"}");
        assertThat(response)
                .as("the fixture must actually retrieve something, or identical responses prove nothing")
                .contains("OrderService");
        assertThat(response).contains("OrderRepository");
    }

    // ---- FR-003: each advertised default equals the omission behaviour ---------------------------

    @Test
    void omittingTheFourDefaultOnControlsBehavesAsTheAdvertisedDefaultOn() throws Exception {
        // Four members are default-ON: roleDemote (since 296), graphExpand (since feature 314 /
        // ROADMAP #105), subjectSeed (since feature 319 / ROADMAP #85) and subjectAnchor (since feature
        // 483 / ROADMAP #323). The declarations say `default: true`; this is what makes that a MEASURED
        // statement rather than a copied one.
        String omitted = search("{\"query\":\"OrderService\"}");
        for (String control : List.of("roleDemote", "graphExpand", "subjectSeed", "subjectAnchor")) {
            assertThat(search("{\"query\":\"OrderService\",\"" + control + "\":true}"))
                    .as("omission must equal an explicit %s:true", control)
                    .isEqualTo(omitted);
            assertThat(declaredDefault(control).asBoolean())
                    .as("%s advertises default true, and that must be the value omission behaves like",
                            control)
                    .isTrue();
        }
    }

    @Test
    void anExplicitFalseStillTurnsTheDefaultOnControlsOff() throws Exception {
        // The other half of a flipped default, and the half that is easy to lose: an agent must still
        // be able to ask for the pre-314 lexical posture. If `graphExpand:false` were silently ignored
        // the advertised contract would be a lie in the direction nobody checks.
        String omitted = search("{\"query\":\"OrderService\"}");
        assertThat(search("{\"query\":\"OrderService\",\"graphExpand\":false}"))
                .as("an explicit graphExpand:false must differ from the now-ON default")
                .isNotEqualTo(omitted);
        // Feature 319: the same half for subjectSeed, and it is asserted over the RANKED ROWS rather
        // than the whole envelope. Written the other way first, and it failed for the right reason:
        // feature 299 emits its subject_seed code INDEPENDENT of the expansion gate, so with
        // expansion off the two postures differ in DIAGNOSTICS while being identical in ranking.
        // Whole-envelope equality would have described that honest difference as a defect — the same
        // over-broad-assertion mistake the spec gate caught in this feature's opt-out wording.
        String lexicalOmitted = search("{\"query\":\"OrderService\",\"graphExpand\":false}");
        String lexicalOptOut =
                search("{\"query\":\"OrderService\",\"graphExpand\":false,\"subjectSeed\":false}");
        assertThat(rankedRows(lexicalOptOut))
                .as("with expansion off, subject seeding has nowhere to inject, so the RANKING is "
                        + "identical — what differs is the control's own honesty diagnostic")
                .isEqualTo(rankedRows(lexicalOmitted));
        assertThat(lexicalOmitted)
                .as("...and that diagnostic is present, which is why the envelopes are not equal")
                .contains("subject_seed.");
        assertThat(lexicalOptOut).doesNotContain("subject_seed.");
    }

    /** The `data` array of a rendered response — the ranking, without the envelope around it. */
    private static String rankedRows(String response) throws Exception {
        return JSON.readTree(response).path("data").toString();
    }

    @Test
    void omittingTheThreeDefaultOffControlsBehavesAsTheAdvertisedDefaultOff() throws Exception {
        // Feature 319 moved `subjectSeed` out of this list and into the default-ON one above, and
        // feature 483 moved `subjectAnchor` the same way (three remain). The two
        // lists are checked against the DECLARED default on every iteration, so a control that moves
        // between them without its declaration moving fails here rather than drifting.
        String omitted = search("{\"query\":\"OrderService\"}");
        for (String control : List.of("implExpand", "memberSeed", "recallFloor")) {
            assertThat(search("{\"query\":\"OrderService\",\"" + control + "\":false}"))
                    .as("omission must equal an explicit %s:false", control)
                    .isEqualTo(omitted);
            assertThat(declaredDefault(control).asBoolean())
                    .as("%s advertises default false", control)
                    .isFalse();
        }
    }

    @Test
    void theUnsetRegistryNamesAdvertiseNoDefaultAndOmissionIsTheirUnsetState() throws Exception {
        // FR-003's harder half: these two are genuinely unset, so there is no value to advertise. The
        // test that they carry no `default` lives in retrieval-mcp; here we check the behavioural side.
        //
        // Feature 314 changed HOW this is checked but not what it means. Before the flip, expansion was
        // off by default and the two names were inert against the default request, so equality with the
        // omitted response was the evidence. With expansion default-ON they are no longer inert there,
        // so the inertness is measured where it still holds — against an explicitly expansion-OFF
        // request. Keeping the old assertion would have tested that a live control does nothing.
        String lexical = search("{\"query\":\"OrderService\",\"graphExpand\":false}");
        assertThat(search("{\"query\":\"OrderService\",\"graphExpand\":false,"
                + "\"tieBreak\":\"alphabetical\"}"))
                .as("with expansion off, naming a tie-break rule changes nothing — it is inert, which is "
                        + "exactly why declaring one of the names as THE default would be false")
                .isEqualTo(lexical);
        assertThat(search("{\"query\":\"OrderService\",\"graphExpand\":false,"
                + "\"appendixPlacement\":\"trailing\"}"))
                .isEqualTo(lexical);
    }

    // ---- FR-005 / T009 + T017a: the maxDepth disposition, as a PAIRED oracle ---------------------

    @Test
    void maxDepthIsInertOnSearchAndItsDescriptionSaysSo() throws Exception {
        // Neither half can be satisfied by choosing convenient wording afterwards: the description must
        // match the measured behaviour, and the behaviour is measured over a real index where a genuine
        // depth control WOULD change the answer.
        String shallow = search("{\"query\":\"OrderService\",\"maxDepth\":1}");
        String deep = search("{\"query\":\"OrderService\",\"maxDepth\":99}");
        boolean identical = shallow.equals(deep);

        String description = declaredProperty("maxDepth").path("description").asText();
        if (identical) {
            assertThat(description)
                    .as("maxDepth was measured INERT on search_artifacts, so the declaration must say so "
                            + "rather than imply an effect the tool does not have (FR-005 disposition b)")
                    .contains("WITHOUT EFFECT");
        } else {
            assertThat(description)
                    .as("maxDepth was measured EFFECTIVE, so the declaration must NOT claim it is inert")
                    .doesNotContain("WITHOUT EFFECT");
        }

        // And record which branch actually fired, so a reader of the failure output knows.
        assertThat(identical)
                .as("research D5 found zero maxDepth references in the search_artifacts service path; "
                        + "this is the executable form of that finding")
                .isTrue();
    }

    // FR-008 (rejection behaviour is untouched) is asserted at the DISPATCH seam, where the rejection
    // actually happens — see SchemaDeclarationDoesNotLoosenTheSeamTest in retrieval-mcp. Asserting it
    // here would test the tool, which never sees an unknown key: the gateway rejects it first.

    private static JsonNode declaredProperty(String name) {
        return JSON.valueToTree(ToolDocsService.docs("search_artifacts", "params"))
                .path("properties").path(name);
    }

    private static JsonNode declaredDefault(String name) {
        return declaredProperty(name).path("default");
    }
}
