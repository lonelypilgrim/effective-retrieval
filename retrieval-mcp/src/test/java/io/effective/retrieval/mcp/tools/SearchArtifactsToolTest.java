package io.effective.retrieval.mcp.tools;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.JsonNode;
import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ContinuationMetadata;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RefinementHint;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class SearchArtifactsToolTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path projectRoot;

    @Test
    void returnsJsonCompatibleResponseConfidence() throws JsonProcessingException {
        RankedResult exact = result("java.class:OrderService", Confidence.EXACT, 1);
        RankedResult heuristic = result("java.method:OrderDao.save", Confidence.HEURISTIC, 2);
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("generation-1",
                List.of(exact, heuristic), "2 ranked result(s)", List.of(exact.artifactId(), heuristic.artifactId()),
                false, 512, null, List.of(), ResponseConfidenceCalculator.fromRankedResults(List.of(exact, heuristic)));
        CapturingRetrievalService service = new CapturingRetrievalService(response);
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        AgentNavigationResponse<RankedResult> result = tool.handle(Map.of("query", "order", "maxResults", 2));
        String json = JSON.writeValueAsString(result);

        assertThat(service.lastControls.maxResults()).isEqualTo(2);
        assertThat(result.responseConfidence().highest()).isEqualTo(Confidence.EXACT);
        assertThat(result.responseConfidence().lowest()).isEqualTo(Confidence.HEURISTIC);
        assertThat(json).contains("\"responseConfidence\"");
        assertThat(json).contains("\"countsByBand\":{\"EXACT\":1,\"HEURISTIC\":1}");
    }

    @Test
    void threadsIncludeFuzzyMatchesInputIntoControls() {
        // Feature 133 (I-1): the includeFuzzyMatches MCP input must reach RetrievalControls.
        RankedResult exact = result("java.class:OrderService", Confidence.EXACT, 1);
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("generation-1",
                List.of(exact), "1 ranked result(s)", List.of(exact.artifactId()),
                false, 512, null, List.of(), ResponseConfidenceCalculator.fromRankedResults(List.of(exact)));
        CapturingRetrievalService service = new CapturingRetrievalService(response);
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        tool.handle(Map.of("query", "order", "includeFuzzyMatches", true));
        assertThat(service.lastControls.includeFuzzyMatches()).isTrue();

        tool.handle(Map.of("query", "order"));
        assertThat(service.lastControls.includeFuzzyMatches())
                .as("absent ⇒ suppression on (false)").isFalse();

        // Feature 176 (FR-014): the removed include_fuzzy_matches snake alias is no longer honored.
        tool.handle(Map.of("query", "order", "include_fuzzy_matches", "true"));
        assertThat(service.lastControls.includeFuzzyMatches())
                .as("snake_case alias removed ⇒ still suppressed (false)").isFalse();
    }

    @Test
    void threadsImplExpandInputIntoControls() {
        RankedResult exact = result("java.class:OrderService", Confidence.EXACT, 1);
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("generation-1",
                List.of(exact), "1 ranked result(s)", List.of(exact.artifactId()),
                false, 512, null, List.of(), ResponseConfidenceCalculator.fromRankedResults(List.of(exact)));
        CapturingRetrievalService service = new CapturingRetrievalService(response);
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        tool.handle(Map.of("query", "order", "implExpand", true));
        assertThat(service.lastControls.implExpand()).isTrue();

        tool.handle(Map.of("query", "order"));
        assertThat(service.lastControls.implExpand())
                .as("absent ⇒ impl expansion OFF (false)").isFalse();
    }

    @Test
    void threadsRecallFloorInputIntoControls() {
        RankedResult exact = result("java.class:OrderService", Confidence.EXACT, 1);
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("generation-1",
                List.of(exact), "1 ranked result(s)", List.of(exact.artifactId()),
                false, 512, null, List.of(), ResponseConfidenceCalculator.fromRankedResults(List.of(exact)));
        CapturingRetrievalService service = new CapturingRetrievalService(response);
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        tool.handle(Map.of("query", "order", "recallFloor", true));
        assertThat(service.lastControls.recallFloor()).isTrue();

        tool.handle(Map.of("query", "order"));
        assertThat(service.lastControls.recallFloor())
                .as("absent ⇒ recall floor OFF (false)").isFalse();
    }

    @Test
    void threadsRoleDemoteInputIntoControls() {
        RankedResult exact = result("java.class:OrderService", Confidence.EXACT, 1);
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("generation-1",
                List.of(exact), "1 ranked result(s)", List.of(exact.artifactId()),
                false, 512, null, List.of(), ResponseConfidenceCalculator.fromRankedResults(List.of(exact)));
        CapturingRetrievalService service = new CapturingRetrievalService(response);
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        tool.handle(Map.of("query", "order", "roleDemote", false));
        assertThat(service.lastControls.roleDemote()).isFalse();

        tool.handle(Map.of("query", "order"));
        assertThat(service.lastControls.roleDemote())
                .as("absent ⇒ role demote ON (true)").isTrue();
    }

    @Test
    void threadsCollapseMembersInputIntoControls() {
        RankedResult exact = result("java.class:OrderService", Confidence.EXACT, 1);
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("generation-1",
                List.of(exact), "1 ranked result(s)", List.of(exact.artifactId()),
                false, 512, null, List.of(), ResponseConfidenceCalculator.fromRankedResults(List.of(exact)));
        CapturingRetrievalService service = new CapturingRetrievalService(response);
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        tool.handle(Map.of("query", "order", "collapseMembers", true));
        assertThat(service.lastControls.collapseMembers()).isTrue();

        tool.handle(Map.of("query", "order"));
        assertThat(service.lastControls.collapseMembers())
                .as("absent ⇒ collapse OFF (false)").isFalse();
    }

    @Test
    void threadsGraphExpandInputIntoControls() {
        // Feature 280 (T026/T027): the graphExpand MCP input must reach RetrievalControls.graphExpand.
        RankedResult exact = result("java.class:OrderService", Confidence.EXACT, 1);
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("generation-1",
                List.of(exact), "1 ranked result(s)", List.of(exact.artifactId()),
                false, 512, null, List.of(), ResponseConfidenceCalculator.fromRankedResults(List.of(exact)));
        CapturingRetrievalService service = new CapturingRetrievalService(response);
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        tool.handle(Map.of("query", "order", "graphExpand", true));
        assertThat(service.lastControls.graphExpand()).isTrue();

        // Feature 314 (ROADMAP #105): the default flipped to ON, so omission now means ON. Both
        // directions are pinned, because "absent" and "explicitly false" must stay distinguishable
        // from the tool's point of view even when one of them agrees with the default.
        tool.handle(Map.of("query", "order"));
        assertThat(service.lastControls.graphExpand())
                .as("absent ⇒ graph expansion ON (the shipped default since feature 314)").isTrue();

        tool.handle(Map.of("query", "order", "graphExpand", false));
        assertThat(service.lastControls.graphExpand())
                .as("an explicit false must still turn it off — the direction nobody checks once the "
                        + "default agrees with the other one").isFalse();
    }

    @Test
    void threadsSubjectSeedInputIntoControls() {
        // Feature 299 (T010): the subjectSeed MCP input must reach RetrievalControls.subjectSeed via the
        // allow-list + parse (same precedent as graphExpand).
        RankedResult exact = result("java.class:OrderService", Confidence.EXACT, 1);
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("generation-1",
                List.of(exact), "1 ranked result(s)", List.of(exact.artifactId()),
                false, 512, null, List.of(), ResponseConfidenceCalculator.fromRankedResults(List.of(exact)));
        CapturingRetrievalService service = new CapturingRetrievalService(response);
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        tool.handle(Map.of("query", "order", "subjectSeed", true));
        assertThat(service.lastControls.subjectSeed()).isTrue();

        tool.handle(Map.of("query", "order"));
        assertThat(service.lastControls.subjectSeed())
                .as("feature 319: absent ⇒ subject seeding ON, matching the advertised default")
                .isTrue();

        tool.handle(Map.of("query", "order", "subjectSeed", false));
        assertThat(service.lastControls.subjectSeed()).as("explicit false ⇒ OFF").isFalse();
    }

    @Test
    void threadsAppendixPlacementInputIntoControls() {
        // Feature 310 (FR-016/FR-018): the appendixPlacement MCP input reaches
        // RetrievalControls.appendixPlacement verbatim. NO validation happens here on purpose — an
        // unrecognised name resolves to the default at request time and the response reports what
        // actually ran, so a typo degrades the ordering instead of failing a valid retrieval.
        RankedResult exact = result("java.class:OrderService", Confidence.EXACT, 1);
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("generation-1",
                List.of(exact), "1 ranked result(s)", List.of(exact.artifactId()),
                false, 512, null, List.of(), ResponseConfidenceCalculator.fromRankedResults(List.of(exact)));
        CapturingRetrievalService service = new CapturingRetrievalService(response);
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        tool.handle(Map.of("query", "order", "appendixPlacement", "trailing"));
        assertThat(service.lastControls.appendixPlacement()).isEqualTo("trailing");

        tool.handle(Map.of("query", "order", "appendixPlacement", "reserved-budget"));
        assertThat(service.lastControls.appendixPlacement()).isEqualTo("reserved-budget");

        tool.handle(Map.of("query", "order"));
        assertThat(service.lastControls.appendixPlacement())
                .as("absent ⇒ unset (null), so the default applies when expansion is on").isNull();

        tool.handle(Map.of("query", "order", "appendixPlacement", "no-such-strategy"));
        assertThat(service.lastControls.appendixPlacement())
                .as("an unknown name is carried verbatim; the registry resolves it, not the parser")
                .isEqualTo("no-such-strategy");
    }

    @Test
    void threadsTieBreakInputIntoControls() {
        // Feature 311 (FR-018): the `tieBreak` MCP input reaches RetrievalControls.tieBreak verbatim.
        // NO validation here on purpose — an unrecognised name resolves to the default at request time
        // and the response reports which rule actually ran, so a typo degrades the ordering rather
        // than failing a valid retrieval.
        //
        // NOTE the name must ALSO be in McpServerMain's parameter allow-list; omitting it there fails
        // the call with `invalid_parameters` BEFORE this tool is reached, so a green test here would
        // still leave the control unusable over a real stdio session.
        RankedResult exact = result("java.class:OrderService", Confidence.EXACT, 1);
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("generation-1",
                List.of(exact), "1 ranked result(s)", List.of(exact.artifactId()),
                false, 512, null, List.of(), ResponseConfidenceCalculator.fromRankedResults(List.of(exact)));
        CapturingRetrievalService service = new CapturingRetrievalService(response);
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        tool.handle(Map.of("query", "order", "tieBreak", "alphabetical"));
        assertThat(service.lastControls.tieBreak()).isEqualTo("alphabetical");

        tool.handle(Map.of("query", "order", "tieBreak", "subject-coupling"));
        assertThat(service.lastControls.tieBreak()).isEqualTo("subject-coupling");

        tool.handle(Map.of("query", "order"));
        assertThat(service.lastControls.tieBreak())
                .as("absent ⇒ unset (null), so the default rule applies when an appendix is produced")
                .isNull();

        tool.handle(Map.of("query", "order", "tieBreak", "no-such-rule"));
        assertThat(service.lastControls.tieBreak())
                .as("an unknown name is carried verbatim; the registry resolves it, not the parser")
                .isEqualTo("no-such-rule");
    }

    @Test
    void tieBreakSurvivesTheRestOfTheControlChain() {
        // The same regression shape that feature 310 shipped: it added a component and updated twelve
        // of thirteen withX copy methods, and because the tool sets the control BEFORE applying
        // phaseFilter/minConfidence, withPhaseFilter silently dropped it on the way to the service —
        // past a green full `clean verify`. Pinned here for `tieBreak` as well as reflectively.
        RankedResult exact = result("java.class:OrderService", Confidence.EXACT, 1);
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("generation-1",
                List.of(exact), "1 ranked result(s)", List.of(exact.artifactId()),
                false, 512, null, List.of(), ResponseConfidenceCalculator.fromRankedResults(List.of(exact)));
        CapturingRetrievalService service = new CapturingRetrievalService(response);
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        tool.handle(Map.of("query", "order", "tieBreak", "alphabetical",
                "appendixPlacement", "trailing",
                "phaseFilter", List.of("GRAPH"), "minConfidence", "EXACT",
                "graphExpand", true, "subjectSeed", true));

        assertThat(service.lastControls.tieBreak())
                .as("the rule must survive every later withX in the tool's control chain")
                .isEqualTo("alphabetical");
        assertThat(service.lastControls.appendixPlacement())
                .as("and must not have displaced its sibling")
                .isEqualTo("trailing");
        assertThat(service.lastControls.graphExpand()).isTrue();
        assertThat(service.lastControls.phaseFilter()).containsExactly(MatchPhase.GRAPH);
    }

    @Test
    void threadsAppendixWindowInputIntoControls() {
        // Feature 364 (FR-010): the `appendixWindow` MCP input reaches RetrievalControls verbatim.
        // NO validation here, for the same reason as its two siblings — an unrecognised name resolves
        // to `reserved` at request time and the response reports which window actually ran.
        //
        // NOTE the name must ALSO be in McpServerMain's parameter allow-list; omitting it there fails
        // the call with `invalid_parameters` BEFORE this tool is reached, so a green test here would
        // still leave the control unusable over a real stdio session. That parity is pinned across
        // the WHOLE surface by ParameterSurfaceDriftTest (advertised keys == accepted keys), so no
        // per-control allow-list test is needed here.
        RankedResult exact = result("java.class:OrderService", Confidence.EXACT, 1);
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("generation-1",
                List.of(exact), "1 ranked result(s)", List.of(exact.artifactId()),
                false, 512, null, List.of(), ResponseConfidenceCalculator.fromRankedResults(List.of(exact)));
        CapturingRetrievalService service = new CapturingRetrievalService(response);
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        tool.handle(Map.of("query", "order", "appendixWindow", "additive"));
        assertThat(service.lastControls.appendixWindow()).isEqualTo("additive");

        tool.handle(Map.of("query", "order", "appendixWindow", "reserved"));
        assertThat(service.lastControls.appendixWindow()).isEqualTo("reserved");

        tool.handle(Map.of("query", "order"));
        assertThat(service.lastControls.appendixWindow())
                .as("absent \u21d2 unset (null), so the shipped `reserved` behaviour applies")
                .isNull();

        tool.handle(Map.of("query", "order", "appendixWindow", "aditive"));
        assertThat(service.lastControls.appendixWindow())
                .as("an unknown name is carried verbatim; the registry resolves it, not the parser")
                .isEqualTo("aditive");
    }

    @Test
    void appendixWindowSurvivesTheRestOfTheControlChain() {
        // The third instance of the shape feature 310 shipped. The tool sets this control BEFORE
        // applying phaseFilter/minConfidence, so a wither that dropped it would be invisible to the
        // parse test above and to a full green `clean verify` -- which is exactly how 310's defect
        // survived. Asserted alongside BOTH siblings, so a fix that preserved one by clobbering
        // another cannot pass.
        RankedResult exact = result("java.class:OrderService", Confidence.EXACT, 1);
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("generation-1",
                List.of(exact), "1 ranked result(s)", List.of(exact.artifactId()),
                false, 512, null, List.of(), ResponseConfidenceCalculator.fromRankedResults(List.of(exact)));
        CapturingRetrievalService service = new CapturingRetrievalService(response);
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        tool.handle(Map.of("query", "order", "appendixWindow", "additive",
                "tieBreak", "alphabetical", "appendixPlacement", "trailing",
                "phaseFilter", List.of("GRAPH"), "minConfidence", "EXACT",
                "graphExpand", true, "subjectSeed", true));

        assertThat(service.lastControls.appendixWindow())
                .as("the window must survive every later withX in the tool's control chain")
                .isEqualTo("additive");
        assertThat(service.lastControls.tieBreak())
                .as("and must not have displaced either sibling")
                .isEqualTo("alphabetical");
        assertThat(service.lastControls.appendixPlacement()).isEqualTo("trailing");
        assertThat(service.lastControls.graphExpand()).isTrue();
        assertThat(service.lastControls.phaseFilter()).containsExactly(MatchPhase.GRAPH);
    }

    @Test
    void appendixPlacementSurvivesTheRestOfTheControlChain() {
        // The regression this pins: feature 310 added the component and updated twelve of thirteen
        // withX copy methods. withPhaseFilter kept the old constructor call, and because the tool
        // sets the placement BEFORE applying phaseFilter/minConfidence, the strategy was silently
        // dropped on the way to the service — a live probe reported `reserved-budget` for a request
        // that asked for `trailing`. A full `clean verify` was green throughout.
        RankedResult exact = result("java.class:OrderService", Confidence.EXACT, 1);
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("generation-1",
                List.of(exact), "1 ranked result(s)", List.of(exact.artifactId()),
                false, 512, null, List.of(), ResponseConfidenceCalculator.fromRankedResults(List.of(exact)));
        CapturingRetrievalService service = new CapturingRetrievalService(response);
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        tool.handle(Map.of("query", "order", "appendixPlacement", "trailing",
                "phaseFilter", List.of("GRAPH"), "minConfidence", "EXACT",
                "graphExpand", true, "subjectSeed", true));

        assertThat(service.lastControls.appendixPlacement())
                .as("the strategy must survive every later withX in the tool's control chain")
                .isEqualTo("trailing");
        assertThat(service.lastControls.graphExpand()).isTrue();
        assertThat(service.lastControls.phaseFilter()).containsExactly(MatchPhase.GRAPH);
    }

    @Test
    void threadsMemberSeedInputIntoControls() {
        // Feature 309 (S1): the memberSeed MCP input reaches RetrievalControls.memberSeed through the
        // allow-list + parse, and is INDEPENDENT of subjectSeed at this layer — the two-flag interaction
        // is a service-layer rule (FR-006), not a parsing rule.
        RankedResult exact = result("java.class:OrderService", Confidence.EXACT, 1);
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("generation-1",
                List.of(exact), "1 ranked result(s)", List.of(exact.artifactId()),
                false, 512, null, List.of(), ResponseConfidenceCalculator.fromRankedResults(List.of(exact)));
        CapturingRetrievalService service = new CapturingRetrievalService(response);
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        tool.handle(Map.of("query", "order", "memberSeed", true));
        assertThat(service.lastControls.memberSeed()).isTrue();

        // Feature 319 re-expressed this assertion rather than deleting it. Its point is that parsing
        // `memberSeed` does not SET `subjectSeed`; before the default flip, "absent means false" made
        // that visible for free. Now that absent means true, the only way to still see it is to pin
        // subjectSeed explicitly off in the same call — if the parse layer ever started implying it,
        // the explicit false would be overwritten and this would fail. Asserting against the default
        // would have quietly turned a real invariant into a tautology.
        tool.handle(Map.of("query", "order", "memberSeed", true, "subjectSeed", false));
        assertThat(service.lastControls.memberSeed()).isTrue();
        assertThat(service.lastControls.subjectSeed())
                .as("memberSeed must not silently imply subjectSeed at the parse layer").isFalse();

        tool.handle(Map.of("query", "order"));
        assertThat(service.lastControls.memberSeed())
                .as("absent ⇒ member seeding OFF (false)").isFalse();

        tool.handle(Map.of("query", "order", "memberSeed", false));
        assertThat(service.lastControls.memberSeed()).as("explicit false ⇒ OFF").isFalse();

        tool.handle(Map.of("query", "order", "memberSeed", "not-a-boolean"));
        assertThat(service.lastControls.memberSeed())
                .as("a malformed value falls back to OFF rather than throwing").isFalse();
    }

    @Test
    void threadsSubjectAnchorInputIntoControls() {
        // Feature 402 (FR-003): the subjectAnchor MCP input reaches RetrievalControls.subjectAnchor through
        // the allow-list + parse, and is INDEPENDENT of subjectSeed at this layer — the two-flag dependency
        // (promotion needs seeding) is a service-layer rule (FR-004), not a parsing rule.
        RankedResult exact = result("java.class:OrderService", Confidence.EXACT, 1);
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("generation-1",
                List.of(exact), "1 ranked result(s)", List.of(exact.artifactId()),
                false, 512, null, List.of(), ResponseConfidenceCalculator.fromRankedResults(List.of(exact)));
        CapturingRetrievalService service = new CapturingRetrievalService(response);
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        tool.handle(Map.of("query", "order", "subjectAnchor", true));
        assertThat(service.lastControls.subjectAnchor()).isTrue();

        tool.handle(Map.of("query", "order", "subjectAnchor", true, "subjectSeed", false));
        assertThat(service.lastControls.subjectAnchor()).isTrue();
        assertThat(service.lastControls.subjectSeed())
                .as("subjectAnchor must not silently imply subjectSeed at the parse layer").isFalse();

        // Feature 483 Stage 2 (482 FR-008): absent ⇒ ON at the served parse; explicit false is the
        // pre-flip posture (below).
        tool.handle(Map.of("query", "order"));
        assertThat(service.lastControls.subjectAnchor()).as("absent ⇒ ON (true) since 483").isTrue();

        tool.handle(Map.of("query", "order", "subjectAnchor", false));
        assertThat(service.lastControls.subjectAnchor()).as("explicit false ⇒ OFF").isFalse();

        tool.handle(Map.of("query", "order", "subjectAnchor", "not-a-boolean", "graphExpand", false));
        assertThat(service.lastControls.subjectAnchor())
                .as("a malformed value falls back to OFF rather than throwing").isFalse();
        assertThat(service.lastControls.graphExpand()).as("…and the other controls still apply").isFalse();
    }

    @Test
    void malformedSubjectSeedValueRejectedButOtherControlsApply() {
        // Feature 299 (T010/RC-003/I3): a malformed subjectSeed value falls back to OFF (reject the bad
        // value) while the OTHER supplied controls still apply ("drop bad, apply good").
        RankedResult exact = result("java.class:OrderService", Confidence.EXACT, 1);
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("generation-1",
                List.of(exact), "1 ranked result(s)", List.of(exact.artifactId()),
                false, 512, null, List.of(), ResponseConfidenceCalculator.fromRankedResults(List.of(exact)));
        CapturingRetrievalService service = new CapturingRetrievalService(response);
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        tool.handle(Map.of("query", "order", "subjectSeed", "notabool", "graphExpand", true));

        assertThat(service.lastControls.subjectSeed()).as("malformed ⇒ OFF").isFalse();
        assertThat(service.lastControls.graphExpand()).as("the other control still applies").isTrue();
    }

    @Test
    void passesCursorInputAndReturnsContinuationCursor() {
        ContinuationMetadata continuation = new ContinuationMetadata("next-cursor", 2,
                "search order --cursor next-cursor", List.of("filter artifact kind"), true, List.of());
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("generation-1",
                List.of(result("java.class:OrderService", Confidence.EXACT, 1)), "1 ranked result(s)",
                List.of("java.class:OrderService"), true, 256, continuation, List.of(),
                ResponseConfidenceCalculator.fromRankedResults(List.of(result("java.class:OrderService",
                        Confidence.EXACT, 1))));
        CapturingRetrievalService service = new CapturingRetrievalService(response);
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        AgentNavigationResponse<RankedResult> result = tool.handle(Map.of(
                "query", "order",
                "kind", "java.class",
                "module", "orders",
                "cursor", "input-cursor",
                "maxResults", 2));

        assertThat(service.lastCursor).isEqualTo("input-cursor");
        assertThat(result.continuation().cursor()).isEqualTo("next-cursor");
        assertThat(result.continuation().offset()).isEqualTo(2);
    }

    @Test
    void schemaDeclaresCursorInputAndContinuationOutputFields() throws java.io.IOException {
        JsonNode schema = JSON.readTree(SearchArtifactsToolTest.class.getResourceAsStream(
                "/mcp/tools/search_artifacts.schema.json"));

        JsonNode input = schema.at("/inputSchema/properties");
        assertThat(input.has("cursor")).isTrue();
        assertThat(input.has("kindFilter")).isTrue();
        assertThat(input.has("moduleFilter")).isTrue();
        assertThat(input.has("maxResults")).isTrue();
        // Feature 176 (FR-013): the snake_case max_results alias is removed from the schema.
        assertThat(input.has("max_results")).isFalse();

        // 187: the direct payload schema is now oneOf[0] (oneOf[1] = the deferred-delivery envelope).
        JsonNode continuation = schema.at("/outputSchema/oneOf/0/properties/continuation/properties");
        assertThat(continuation.has("cursor")).isTrue();
        assertThat(continuation.has("offset")).isTrue();
        assertThat(continuation.has("followupQuery")).isTrue();
        assertThat(continuation.has("narrowingHints")).isTrue();
        assertThat(continuation.has("hasMore")).isTrue();
        assertThat(continuation.has("diagnostics")).isTrue();
    }

    @Test
    void returnsTopLevelStructuredRefinementHints() throws JsonProcessingException {
        RefinementHint hint = new RefinementHint(SearchDiagnosticCodes.KIND_FILTER_SUGGESTED,
                Map.of("kind", "java.class"), "Restrict results to the dominant artifact kind.");
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("generation-1",
                List.of(), "0 ranked result(s)", List.of(), false, 2, null, List.of(),
                ResponseConfidenceCalculator.fromRankedResults(List.of()), List.of(hint));
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(new CapturingRetrievalService(response)));

        AgentNavigationResponse<RankedResult> result = tool.handle(Map.of("query", "order"));
        String json = JSON.writeValueAsString(result);

        assertThat(result.refinementHints()).containsExactly(hint);
        assertThat(json).contains("\"refinementHints\"");
        assertThat(json).contains("\"reason\":\"search.kind_filter_suggested\"");
        assertThat(json).contains("\"suggestedPatch\":{\"kind\":\"java.class\"}");
        assertThat(json).contains("\"expectedEffect\":\"Restrict results to the dominant artifact kind.\"");
    }

    /**
     * Feature 390 (FR-011a / T016): every query-carrying hint code serializes the bounded reference
     * and never the caller's query text. Hints are built through the production helper so this test
     * pins the served JSON shape of the real fragment, not a hand-typed map.
     */
    @Test
    void queryCarryingHintsSerializeTheBoundedReferenceNeverTheQuery() throws JsonProcessingException {
        java.util.List<String> issued = java.util.List.of("noclassdeffounderror", "ha", "configuration");
        java.util.function.ToIntFunction<String> cost = s -> s.getBytes(java.nio.charset.StandardCharsets.UTF_8).length + 3;
        java.util.List<String> codes = java.util.List.of(
                SearchDiagnosticCodes.BM25_RECALL_FLOOR_APPLIED, SearchDiagnosticCodes.SUBJECT_SEED_APPLIED,
                SearchDiagnosticCodes.SUBJECT_SEED_NO_SUBJECT, SearchDiagnosticCodes.MEMBER_SEED_APPLIED,
                SearchDiagnosticCodes.MEMBER_SEED_NOT_APPLIED);
        for (String code : codes) {
            Map<String, Object> patch = new java.util.LinkedHashMap<>(
                    io.effective.retrieval.core.runtime.shaping.HintQueryTerms.reference(issued, cost,
                            io.effective.retrieval.core.runtime.shaping.HintQueryTerms.HINT_TERM_BUDGET));
            patch.put("keptCount", 2);
            RefinementHint hint = new RefinementHint(code, patch, "effect");
            AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("generation-1",
                    List.of(), "0 ranked result(s)", List.of(), false, 2, null, List.of(),
                    ResponseConfidenceCalculator.fromRankedResults(List.of()), List.of(hint));
            SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(new CapturingRetrievalService(response)));

            String json = JSON.writeValueAsString(tool.handle(Map.of("query", "order", "maxResults", 1)));

            // Diff-gate I2: INSERTION order is the wire contract since 390 (Map.copyOf iterated in a
            // per-JVM salted order). The unsorted substring pins queryTerms-then-sibling on the wire.
            assertThat(json).as(code)
                    .contains("\"queryTerms\":[\"noclassdeffounderror\",\"ha\",\"configuration\"],\"keptCount\":2")
                    .doesNotContain("\"query\":\"order\"")
                    .doesNotContain("queryTermsOmitted");
        }
        // The placeholder path: nothing issued -> exactly the 386 stand-in, never request text.
        Map<String, Object> empty = new java.util.LinkedHashMap<>(
                io.effective.retrieval.core.runtime.shaping.HintQueryTerms.reference(List.of(), cost, 256));
        empty.put("keptCount", 0);
        RefinementHint placeholder = new RefinementHint(SearchDiagnosticCodes.BM25_RECALL_FLOOR_APPLIED, empty, "effect");
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("generation-1",
                List.of(), "0 ranked result(s)", List.of(), false, 2, null, List.of(),
                ResponseConfidenceCalculator.fromRankedResults(List.of()), List.of(placeholder));
        String json = JSON.writeValueAsString(new SearchArtifactsTool(new McpRetrievalFacade(
                new CapturingRetrievalService(response))).handle(Map.of("query", "order")));
        assertThat(json).contains("\"query\":\"<your original query>\"").doesNotContain("queryTerms");
    }

    @Test
    void schemaDeclaresStructuredRefinementHints() throws java.io.IOException {
        JsonNode schema = JSON.readTree(SearchArtifactsToolTest.class.getResourceAsStream(
                "/mcp/tools/search_artifacts.schema.json"));

        JsonNode hint = schema.at("/outputSchema/oneOf/0/properties/refinementHints/items/properties");

        assertThat(hint.has("reason")).isTrue();
        assertThat(hint.has("suggestedPatch")).isTrue();
        assertThat(hint.has("expectedEffect")).isTrue();
        // Feature 390 (FR-011a / T017): the schema TEXT states the contract an agent reads.
        String description = hint.path("suggestedPatch").path("description").asText();
        assertThat(description).contains("queryTerms").contains("queryTermsOmitted")
                .contains("<your original query>").contains("never echo");
    }

    @Test
    void normalizesFilterAndLimitAliasesToCanonicalSearchRequest() {
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("generation-1",
                List.of(), "0 ranked result(s)", List.of(), false, 2, null, List.of(),
                ResponseConfidenceCalculator.fromRankedResults(List.of()));
        CapturingRetrievalService service = new CapturingRetrievalService(response);
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        // Feature 176 (FR-013): canonical camelCase only (maxResponseSize/minScore; snake removed).
        tool.handle(Map.of(
                "query", " order ",
                "kindFilter", " java.class ",
                "moduleFilter", " orders ",
                "maxResults", 7,
                "maxResponseSize", 2048,
                "minScore", 0.5));

        assertThat(service.lastQuery).isEqualTo("order");
        // 091a (I2): the positional kindFilter is now null; the kind lands in QueryFilters.kindFilter.
        assertThat(service.lastKindFilter).isNull();
        assertThat(service.lastControls.queryFilters().kindFilter()).containsExactly("java.class");
        assertThat(service.lastModuleFilter).isEqualTo("orders");
        assertThat(service.lastControls.maxResults()).isEqualTo(7);
        assertThat(service.lastControls.maxResponseSize()).isEqualTo(2048);
        assertThat(service.lastControls.minScore()).isEqualTo(0.5);
    }

    @Test
    void schemaDeclaresStructuredFilterInputs() throws java.io.IOException {
        JsonNode schema = JSON.readTree(SearchArtifactsToolTest.class.getResourceAsStream(
                "/mcp/tools/search_artifacts.schema.json"));
        JsonNode input = schema.at("/inputSchema/properties");
        assertThat(input.has("kindFilter")).isTrue();
        assertThat(input.has("producerFilter")).isTrue();
        // Feature 176 (FR-013): the single-string producer/path aliases are removed from the schema.
        assertThat(input.has("producer")).isFalse();
        assertThat(input.has("requiredTokens")).isTrue();
        assertThat(input.has("prohibitedTokens")).isTrue();
        assertThat(input.has("testScope")).isTrue();
        assertThat(input.has("pathFilter")).isTrue();
        assertThat(input.has("path")).isFalse();
        // kindFilter accepts both a single string and an array.
        JsonNode kindType = input.at("/kindFilter/type");
        assertThat(kindType.isArray()).isTrue();
        java.util.List<String> types = new java.util.ArrayList<>();
        kindType.forEach(n -> types.add(n.asText()));
        assertThat(types).containsExactlyInAnyOrder("string", "array");
        // pathFilter accepts both a single string and an array (like kindFilter).
        JsonNode pathType = input.at("/pathFilter/type");
        assertThat(pathType.isArray()).isTrue();
        java.util.List<String> pathTypes = new java.util.ArrayList<>();
        pathType.forEach(n -> pathTypes.add(n.asText()));
        assertThat(pathTypes).containsExactlyInAnyOrder("string", "array");
        // testScope is enumerated.
        java.util.List<String> scopeEnum = new java.util.ArrayList<>();
        input.at("/testScope/enum").forEach(n -> scopeEnum.add(n.asText()));
        assertThat(scopeEnum).containsExactlyInAnyOrder("PROD", "TEST", "ANY");
    }

    @Test
    void schemaDeclaresRankExplanationOptIn() throws java.io.IOException {
        JsonNode schema = JSON.readTree(SearchArtifactsToolTest.class.getResourceAsStream(
                "/mcp/tools/search_artifacts.schema.json"));

        // 093: the opt-in flag (+ snake_case alias) must be advertised, mirroring includeFuzzyMatches.
        JsonNode input = schema.at("/inputSchema/properties");
        assertThat(input.has("includeFuzzyMatches")).isTrue();
        assertThat(input.has("includeRankExplanation")).isTrue();
        // Feature 176 (FR-013): the snake_case include_rank_explanation alias is removed.
        assertThat(input.has("include_rank_explanation")).isFalse();
        assertThat(input.at("/includeRankExplanation/type").asText()).isEqualTo("boolean");
        assertThat(input.at("/includeRankExplanation/default").asBoolean()).isFalse();

        // The per-row output shape is documented (optional nested object — not in any required list).
        JsonNode rankExplanation = schema.at("/outputSchema/oneOf/0/properties/data/items/properties/rankExplanation/properties");
        assertThat(rankExplanation.has("matchTier")).isTrue();
        assertThat(rankExplanation.has("exactIdMatch")).isTrue();
        assertThat(rankExplanation.has("score")).isTrue();
        assertThat(rankExplanation.has("confidence")).isTrue();
        assertThat(rankExplanation.has("matchedFields")).isTrue();
        assertThat(rankExplanation.has("matchedTokens")).isTrue();
        assertThat(rankExplanation.has("rationale")).isTrue();
        assertThat(rankExplanation.has("bm25FalsePositiveRisk")).isTrue();
    }

    // ---- T022: pathFilter MCP parse tests (091b) -----------------------------------------------

    @Test
    void pathFilterParsesFromJsonArray() {
        AgentNavigationResponse<RankedResult> stubResponse = new AgentNavigationResponse<>("gen",
                List.of(), "0 ranked result(s)", List.of(), false, 0, null, List.of(),
                ResponseConfidenceCalculator.fromRankedResults(List.of()));
        CapturingRetrievalService service = new CapturingRetrievalService(stubResponse);
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        tool.handle(Map.of("query", "OrderService",
                "pathFilter", java.util.List.of("**/service/**", "**/repo/**")));

        assertThat(service.lastControls.queryFilters().pathFilter())
                .containsExactlyInAnyOrder("**/service/**", "**/repo/**");
    }

    @Test
    void pathFilterParsesFromSingleString() {
        AgentNavigationResponse<RankedResult> stubResponse = new AgentNavigationResponse<>("gen",
                List.of(), "0 ranked result(s)", List.of(), false, 0, null, List.of(),
                ResponseConfidenceCalculator.fromRankedResults(List.of()));
        CapturingRetrievalService service = new CapturingRetrievalService(stubResponse);
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        tool.handle(Map.of("query", "OrderService", "pathFilter", "**/service/**"));

        assertThat(service.lastControls.queryFilters().pathFilter())
                .containsExactly("**/service/**");
    }

    @Test
    void pathAliasIsNoLongerHonored() {
        // Feature 176 (FR-014): the single-string `path` alias is removed → no path filter applied.
        AgentNavigationResponse<RankedResult> stubResponse = new AgentNavigationResponse<>("gen",
                List.of(), "0 ranked result(s)", List.of(), false, 0, null, List.of(),
                ResponseConfidenceCalculator.fromRankedResults(List.of()));
        CapturingRetrievalService service = new CapturingRetrievalService(stubResponse);
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        tool.handle(Map.of("query", "OrderService", "path", "**/service/**"));

        assertThat(service.lastControls.queryFilters().pathFilter()).isEmpty();
    }

    @Test
    void pathFilterWinsOverPathAliasWhenBothPresent() {
        // Feature 091b (I1): pathFilter wins over path alias when both are present.
        AgentNavigationResponse<RankedResult> stubResponse = new AgentNavigationResponse<>("gen",
                List.of(), "0 ranked result(s)", List.of(), false, 0, null, List.of(),
                ResponseConfidenceCalculator.fromRankedResults(List.of()));
        CapturingRetrievalService service = new CapturingRetrievalService(stubResponse);
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        tool.handle(Map.of("query", "OrderService",
                "pathFilter", "**/service/**",
                "path", "**/repo/**"));

        // pathFilter wins
        assertThat(service.lastControls.queryFilters().pathFilter())
                .containsExactly("**/service/**");
    }

    @Test
    void emptyPathFilterIsNoOpInMcp() {
        AgentNavigationResponse<RankedResult> stubResponse = new AgentNavigationResponse<>("gen",
                List.of(), "0 ranked result(s)", List.of(), false, 0, null, List.of(),
                ResponseConfidenceCalculator.fromRankedResults(List.of()));
        CapturingRetrievalService service = new CapturingRetrievalService(stubResponse);
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        tool.handle(Map.of("query", "OrderService"));

        assertThat(service.lastControls.queryFilters().pathFilter()).isEmpty();
    }

    @Test
    void propagatesMalformedCursorFallbackDiagnostic() {
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        lucene.index(List.of(artifact("java.class:com.example.OrderService001", "OrderService001", 1)),
                "generation-020");
        RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(),
                new GraphSnapshotStore(), new IndexingManifestStore(), projectRoot);
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        AgentNavigationResponse<RankedResult> response = tool.handle(Map.of(
                "query", "OrderService",
                "kind", "java.class",
                "module", "orders",
                "cursor", "broken",
                "maxResults", 1));

        assertThat(response.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.class:com.example.OrderService001");
        assertThat(response.diagnostics()).contains(SearchDiagnosticCodes.INVALID_CURSOR);
    }

    @Test
    void requiredTokensTypeAndMemberReturnTheMethodThroughMcpSurface() {
        // Feature 132 (SC-005): the required-token identifier-field widening reaches the MCP surface
        // end-to-end. The method's searchableText lacks the dotted type token, so the type-qualified
        // required token can only be satisfied via qualifiedNameNormalized (the fix). CLI inherits the
        // same shared LuceneArtifactSearch.withFilters; 091a covers --required parsing parity.
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        Evidence evidence = new Evidence("java-source", "src/PatientServiceImpl.java", 10, 10, "",
                "fixture", Confidence.EXACT);
        Artifact method = new Artifact(
                "java.method:org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)", "java.method", "api",
                "savePatient", "org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)", "summary",
                "save patient persist aggregate", "src/PatientServiceImpl.java", Map.of(), "java-source",
                "generation-132", List.of(evidence));
        lucene.index(List.of(method), "generation-132");
        RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(),
                new GraphSnapshotStore(), new IndexingManifestStore(), projectRoot);
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        AgentNavigationResponse<RankedResult> response = tool.handle(Map.of(
                "query", "PatientServiceImpl savePatient",
                "requiredTokens", List.of("PatientServiceImpl", "savePatient")));

        assertThat(response.data()).extracting(RankedResult::artifactId)
                .containsExactly("java.method:org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)");
        assertThat(response.diagnostics()).doesNotContain("retrieval.no_results");
    }

    @Test
    void matchedTokensSurfacesThroughMcpSearchEnvelopeJsonSerialization() throws JsonProcessingException {
        // 052 FR-008 / 128 T007: matchedTokens MUST be reachable through the REAL MCP wire surface
        // (toPayload, not raw Jackson AgentNavigationResponse) when the FULL projection is requested.
        // Additionally, the CONCISE/default projection MUST OMIT matchedTokens (key-absent).
        // Use a fixture where BM25 wins (no name-substring match, but searchableText has the words).
        LuceneArtifactSearch lucene = new LuceneArtifactSearch();
        Evidence evidence = new Evidence("mcp-052", "src/IndexCoordinator.java", 1, 1,
                "IndexCoordinator", "fixture", Confidence.EXACT);
        Artifact indexCoordinator = new Artifact(
                "java.class:com.example.search.IndexCoordinator",
                "java.class", "orders", "IndexCoordinator", "com.example.search.IndexCoordinator",
                "summary", "coordinates the container module that drives the index search subsystem",
                "src/IndexCoordinator.java:L1", Map.of(), "mcp-052", "generation-020", List.of(evidence));
        lucene.index(List.of(indexCoordinator), "generation-020");
        RetrievalService service = new RetrievalService(null, lucene, new GraphTraversalService(),
                new GraphSnapshotStore(), new IndexingManifestStore(), projectRoot);
        SearchArtifactsTool tool = new SearchArtifactsTool(new McpRetrievalFacade(service));

        // Explicit full projection to test that matchedTokens surfaces through the real wire surface.
        // Feature 133: "container search" is a legitimate free-text query whose tokens are NOT whole
        // name tokens of IndexCoordinator, so it is BM25-only with no name support and would be
        // suppressed by default; this test exercises the BM25 wire surface, so it opts into fuzzy.
        AgentNavigationResponse<RankedResult> response = tool.handle(Map.of(
                "query", "container search",
                "kind", "java.class",
                "module", "orders",
                "detailLevel", "full",
                "includeFuzzyMatches", true,
                "maxResults", 5));

        assertThat(response.data()).isNotEmpty();
        assertThat(response.data().getFirst().matchedTokens())
                .contains("container", "search");

        // Assert via toPayload (the actual MCP wire surface), NOT raw Jackson on AgentNavigationResponse.
        // FULL projection → matchedTokens PRESENT in the wire payload.
        Map<String, Object> fullPayload = SearchArtifactsTool.toPayload(response, io.effective.retrieval.core.api.model.DetailLevel.FULL);
        JsonNode fullJson = JSON.readTree(JSON.writeValueAsString(fullPayload));
        JsonNode tokens = fullJson.path("data").path(0).path("matchedTokens");
        assertThat(tokens.isArray()).as("FULL projection: matchedTokens must be present in the wire payload").isTrue();
        assertThat(tokens.toString()).contains("container").contains("search");

        // CONCISE projection (the new default) → matchedTokens ABSENT from the wire payload (key-absent).
        Map<String, Object> concisePayload = SearchArtifactsTool.toPayload(response, io.effective.retrieval.core.api.model.DetailLevel.STANDARD);
        JsonNode conciseJson = JSON.readTree(JSON.writeValueAsString(concisePayload));
        assertThat(conciseJson.path("data").path(0).has("matchedTokens"))
                .as("CONCISE projection: matchedTokens must be ABSENT (key-absent) from the wire payload")
                .isFalse();
        assertThat(conciseJson.path("data").path(0).has("matchedFields"))
                .as("CONCISE projection: matchedFields must be ABSENT (key-absent) from the wire payload")
                .isFalse();
        assertThat(conciseJson.path("data").path(0).has("explanation"))
                .as("CONCISE projection: explanation must be ABSENT (key-absent) from the wire payload")
                .isFalse();
    }

    @Test
    void seedSubjectIdSurfacesOnStampedRowAndIsAbsentWhenNull() throws JsonProcessingException {
        // Feature 299 FR-010: the machine-readable subject-seed provenance MUST reach the REAL MCP wire
        // surface (toPayload), present on a subject-seeded row and key-ABSENT on a non-seeded row (so the
        // default-off / non-seed payload stays byte-identical). Guards SearchArtifactsTool's emit branch.
        RankedResult stamped = result("test.junit.method:CoverageProbe", Confidence.INFERRED, 1)
                .withSeedSubjectId("java.class:Orchestrator");
        RankedResult plain = result("java.class:OrderService", Confidence.EXACT, 2); // seedSubjectId null
        AgentNavigationResponse<RankedResult> response = new AgentNavigationResponse<>("generation-1",
                List.of(stamped, plain), "2 ranked result(s)", List.of(), false, 512, null, List.of(),
                ResponseConfidenceCalculator.fromRankedResults(List.of(stamped, plain)));

        JsonNode json = JSON.readTree(JSON.writeValueAsString(SearchArtifactsTool.toPayload(
                response, io.effective.retrieval.core.api.model.DetailLevel.STANDARD)));

        assertThat(json.path("data").path(0).path("seedSubjectId").asText())
                .as("subject-seeded row exposes the resolved subject id on the wire")
                .isEqualTo("java.class:Orchestrator");
        assertThat(json.path("data").path(1).has("seedSubjectId"))
                .as("non-seeded row must OMIT seedSubjectId (default-off byte-identity)").isFalse();
    }

    private static RankedResult result(String artifactId, Confidence confidence, int rank) {
        return new RankedResult(artifactId, artifactId, artifactId, "", MatchPhase.EXACT, rank, 1.0,
                List.of("id"), "src/F.java:L1", true, "fixture", confidence);
    }

    private static Artifact artifact(String id, String name, int line) {
        Evidence evidence = new Evidence("mcp-search-test", "src/" + name, line, line,
                name, "fixture", Confidence.EXACT);
        return new Artifact(id, "java.class", "orders", name, "com.example." + name,
                "summary " + name, "OrderService " + name, evidence.sourcePath() + ":L" + line,
                Map.of(), "mcp-search-test", "generation-020", List.of(evidence));
    }

    private static final class CapturingRetrievalService extends RetrievalService {
        private final AgentNavigationResponse<RankedResult> response;
        private String lastQuery;
        private String lastKindFilter;
        private String lastModuleFilter;
        private RetrievalControls lastControls;
        private String lastCursor;

        private CapturingRetrievalService(AgentNavigationResponse<RankedResult> response) {
            this.response = response;
        }

        @Override
        public AgentNavigationResponse<RankedResult> searchArtifactsForAgent(
                String query,
                String kindFilter,
                String moduleFilter,
                RetrievalControls controls
        ) {
            return searchArtifactsForAgent(query, kindFilter, moduleFilter, controls, null, false);
        }

        @Override
        public AgentNavigationResponse<RankedResult> searchArtifactsForAgent(
                String query,
                String kindFilter,
                String moduleFilter,
                RetrievalControls controls,
                String cursor
        ) {
            return searchArtifactsForAgent(query, kindFilter, moduleFilter, controls, cursor, false);
        }

        @Override
        public AgentNavigationResponse<RankedResult> searchArtifactsForAgent(
                String query,
                String kindFilter,
                String moduleFilter,
                RetrievalControls controls,
                String cursor,
                boolean invalidTestScope
        ) {
            return searchArtifactsForAgent(query, kindFilter, moduleFilter, controls, cursor, invalidTestScope,
                    false, false);
        }

        @Override
        public AgentNavigationResponse<RankedResult> searchArtifactsForAgent(
                String query,
                String kindFilter,
                String moduleFilter,
                RetrievalControls controls,
                String cursor,
                boolean invalidTestScope,
                boolean invalidMinConfidence,
                boolean invalidPhase
        ) {
            lastQuery = query;
            lastKindFilter = kindFilter;
            lastModuleFilter = moduleFilter;
            lastControls = controls;
            lastCursor = cursor;
            return response;
        }
    }
}
