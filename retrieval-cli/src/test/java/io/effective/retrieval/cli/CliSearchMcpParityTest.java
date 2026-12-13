package io.effective.retrieval.cli;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ContinuationMetadata;
import io.effective.retrieval.core.api.model.CoordinateSource;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.ModuleSource;
import io.effective.retrieval.core.api.model.PageInfo;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.RangePrecision;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SourceLocation;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.core.runtime.service.search.AppendixWindows;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 126 T013 / 128 T005: CLI search JSON MUST be byte-identical to MCP search payload for the same
 * response and projection (C3 / SC-002 / D2). Feature 128 adds the compact-default parity case:
 * no-projection CLI output must equal {@code toPayload(response, CONCISE)}.
 *
 * <p>130: both surfaces now emit through the shared {@link ResponseJson} choke point (CLI via
 * {@code CliJson}, MCP via {@code wrapToolCallResult}). Parity is therefore defined at the compacted
 * level:
 * {@code cli_stdout.strip() == ResponseJson.toJson(SearchArtifactsTool.toPayload(response, proj))}
 */
class CliSearchMcpParityTest {

    // Full projection (default) — CLI stdout (stripped) == MCP payload serialized
    @Test
    void cliSearchFullProjectionIsByteIdenticalToMcpPayload() throws Exception {
        // Arrange: a deterministic search response
        AgentNavigationResponse<RankedResult> response = buildSearchResponse();
        DetailLevel projection = DetailLevel.FULL;

        // Compute MCP expected bytes (compacted, matching the production wrapToolCallResult path)
        String mcpExpected = ResponseJson.toJson(
                SearchArtifactsTool.toPayload(response, projection));

        // Act: run CLI search and capture stdout
        CliTestFixture.StubFacade facade = facadeReturning(response);
        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "search", "OrderService", "--detailLevel", "full", "--format", "json");

        // Assert: byte-identical (strip the trailing \n)
        assertThat(inv.exitCode()).isEqualTo(0);
        String cliActual = inv.stdout().stripTrailing();
        assertThat(cliActual)
                .as("CLI full-projection search JSON must be byte-identical to MCP payload")
                .isEqualTo(mcpExpected);
    }

    // Concise projection — CLI stdout (stripped) == MCP payload serialized with CONCISE
    @Test
    void cliSearchConciseProjectionIsByteIdenticalToMcpPayload() throws Exception {
        // Arrange
        AgentNavigationResponse<RankedResult> response = buildSearchResponse();
        DetailLevel projection = DetailLevel.STANDARD;

        String mcpExpected = ResponseJson.toJson(
                SearchArtifactsTool.toPayload(response, projection));

        // Act
        CliTestFixture.StubFacade facade = facadeReturning(response);
        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "search", "OrderService", "--detailLevel", "standard", "--format", "json");

        // Assert
        assertThat(inv.exitCode()).isEqualTo(0);
        String cliActual = inv.stdout().stripTrailing();
        assertThat(cliActual)
                .as("CLI concise-projection search JSON must be byte-identical to MCP payload")
                .isEqualTo(mcpExpected);
    }

    // Repeated call with same input produces byte-identical output (determinism check within parity)
    @Test
    void cliSearchParityIsStableAcrossRepeatedCalls() throws Exception {
        AgentNavigationResponse<RankedResult> response = buildSearchResponse();
        CliTestFixture.StubFacade facade = facadeReturning(response);

        CliTestFixture.Invocation first = CliTestFixture.run(facade,
                "search", "OrderService", "--format", "json");
        CliTestFixture.Invocation second = CliTestFixture.run(facade,
                "search", "OrderService", "--format", "json");

        assertThat(first.stdout())
                .as("repeated CLI search calls must produce byte-identical stdout")
                .isEqualTo(second.stdout());
    }

    // Feature 128 T005: default-path parity — no --projection CLI output is byte-identical to
    // toPayload(response, CONCISE). This is the new compact-default path.
    @Test
    void cliSearchDefaultProjectionIsByteIdenticalToMcpConcisePayload() throws Exception {
        // Arrange: a deterministic search response
        AgentNavigationResponse<RankedResult> response = buildSearchResponse();

        // Compute MCP CONCISE expected bytes (compacted, matching production)
        String mcpExpected = ResponseJson.toJson(
                SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD));

        // Act: run CLI search with NO --projection flag (compact default)
        CliTestFixture.StubFacade facade = facadeReturning(response);
        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "search", "OrderService", "--format", "json");

        // Assert: byte-identical (strip the trailing \n)
        assertThat(inv.exitCode()).isEqualTo(0);
        String cliActual = inv.stdout().stripTrailing();
        assertThat(cliActual)
                .as("CLI default (no-projection) search JSON must be byte-identical to MCP CONCISE payload")
                .isEqualTo(mcpExpected);
    }

    // Feature 128 T005: explicit concise projection parity — same as default path
    @Test
    void cliSearchExplicitConciseMatchesDefaultPathBytes() throws Exception {
        AgentNavigationResponse<RankedResult> response = buildSearchResponse();
        CliTestFixture.StubFacade facade = facadeReturning(response);

        CliTestFixture.Invocation defaultInv = CliTestFixture.run(facade,
                "search", "OrderService", "--format", "json");
        CliTestFixture.Invocation explicitConciseInv = CliTestFixture.run(facade,
                "search", "OrderService", "--detailLevel", "standard", "--format", "json");

        assertThat(defaultInv.exitCode()).isEqualTo(0);
        assertThat(explicitConciseInv.exitCode()).isEqualTo(0);
        assertThat(defaultInv.stdout().stripTrailing())
                .as("default (no --projection) and --projection concise must be byte-identical")
                .isEqualTo(explicitConciseInv.stdout().stripTrailing());
    }

    // Feature 131 T011 (FR-009): a paginated response carries the canonical pageInfo.cursor; the CLI JSON
    // must be byte-identical to the MCP payload, so the canonical cursor LOCATION and VALUE match across
    // surfaces (and the 130 FR-020 single-cursor de-dup holds identically on both).
    @Test
    void cliSearchCursorBearingResponseIsByteIdenticalToMcpPayload() throws Exception {
        AgentNavigationResponse<RankedResult> response = buildSearchResponseWithCursor();

        String mcpExpected = ResponseJson.toJson(
                SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD));

        CliTestFixture.StubFacade facade = facadeReturning(response);
        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "search", "OrderService", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        String cliActual = inv.stdout().stripTrailing();
        assertThat(cliActual)
                .as("CLI cursor-bearing search JSON must be byte-identical to the MCP payload")
                .isEqualTo(mcpExpected);
        // Both surfaces expose the canonical cursor exactly once, under pageInfo.cursor.
        assertThat(cliActual).contains("\"pageInfo\"").contains("paginate-cursor-001");
        assertThat(countOccurrences(cliActual, "paginate-cursor-001")).isEqualTo(1);
    }

    // Feature 133 (C-1): a bare valueless --include-fuzzy flag parses (exit 0); previously the option
    // parser would have thrown "Missing value for --include-fuzzy".
    @Test
    void cliSearchAcceptsBareIncludeFuzzyFlag() throws Exception {
        AgentNavigationResponse<RankedResult> response = buildSearchResponse();
        CliTestFixture.StubFacade facade = facadeReturning(response);
        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "search", "OrderService", "--include-fuzzy", "--format", "json");
        assertThat(inv.exitCode()).isEqualTo(0);
    }

    // Feature 133 (I-1): the byte-parity stub ignores controls, so assert the flag is actually THREADED
    // into the RetrievalControls reaching the facade — true with --include-fuzzy, false without.
    @Test
    void cliThreadsIncludeFuzzyFlagIntoControls() throws Exception {
        boolean[] captured = {false};
        boolean[] called = {false};
        CliTestFixture.StubFacade capturing = new CliTestFixture.StubFacade() {
            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
                captured[0] = controls.includeFuzzyMatches();
                called[0] = true;
                return buildSearchResponse();
            }
        };

        CliTestFixture.run(capturing, "search", "OrderService", "--include-fuzzy", "--format", "json");
        assertThat(called[0]).isTrue();
        assertThat(captured[0]).as("--include-fuzzy must set controls.includeFuzzyMatches").isTrue();

        called[0] = false;
        captured[0] = true;
        CliTestFixture.run(capturing, "search", "OrderService", "--format", "json");
        assertThat(called[0]).isTrue();
        assertThat(captured[0]).as("absent flag ⇒ suppression on (false)").isFalse();
    }

    @Test
    void cliSearchAcceptsBareImplExpandFlag() throws Exception {
        AgentNavigationResponse<RankedResult> response = buildSearchResponse();
        CliTestFixture.StubFacade facade = facadeReturning(response);
        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "search", "OrderService", "--impl-expand", "--format", "json");
        assertThat(inv.exitCode()).isEqualTo(0);
    }

    @Test
    void cliThreadsImplExpandFlagIntoControls() throws Exception {
        boolean[] captured = {false};
        boolean[] called = {false};
        CliTestFixture.StubFacade capturing = new CliTestFixture.StubFacade() {
            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
                captured[0] = controls.implExpand();
                called[0] = true;
                return buildSearchResponse();
            }
        };

        CliTestFixture.run(capturing, "search", "OrderService", "--impl-expand", "--format", "json");
        assertThat(called[0]).isTrue();
        assertThat(captured[0]).as("--impl-expand must set controls.implExpand").isTrue();

        called[0] = false;
        captured[0] = true;
        CliTestFixture.run(capturing, "search", "OrderService", "--format", "json");
        assertThat(called[0]).isTrue();
        assertThat(captured[0]).as("absent flag ⇒ impl expansion OFF (false)").isFalse();
    }

    @Test
    void cliImplExpandResponseIsByteIdenticalToMcpPayload() throws Exception {
        AgentNavigationResponse<RankedResult> response = buildSearchResponse();
        String mcpExpected = ResponseJson.toJson(SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD));

        CliTestFixture.StubFacade facade = facadeReturning(response);
        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "search", "OrderService", "--impl-expand", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        assertThat(inv.stdout().stripTrailing())
                .as("CLI --impl-expand search JSON must be byte-identical to MCP payload")
                .isEqualTo(mcpExpected);
    }

    @Test
    void cliThreadsRecallFloorFlagIntoControls() throws Exception {
        boolean[] captured = {false};
        boolean[] called = {false};
        CliTestFixture.StubFacade capturing = new CliTestFixture.StubFacade() {
            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
                captured[0] = controls.recallFloor();
                called[0] = true;
                return buildSearchResponse();
            }
        };

        CliTestFixture.run(capturing, "search", "OrderService", "--recall-floor", "--format", "json");
        assertThat(called[0]).isTrue();
        assertThat(captured[0]).as("--recall-floor must set controls.recallFloor").isTrue();

        called[0] = false;
        captured[0] = true;
        CliTestFixture.run(capturing, "search", "OrderService", "--format", "json");
        assertThat(called[0]).isTrue();
        assertThat(captured[0]).as("absent flag ⇒ recall floor OFF (false)").isFalse();
    }

    @Test
    void cliThreadsNoRoleDemoteFlagIntoControls() throws Exception {
        boolean[] captured = {true};
        boolean[] called = {false};
        CliTestFixture.StubFacade capturing = new CliTestFixture.StubFacade() {
            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
                captured[0] = controls.roleDemote();
                called[0] = true;
                return buildSearchResponse();
            }
        };

        CliTestFixture.run(capturing, "search", "OrderService", "--no-role-demote", "--format", "json");
        assertThat(called[0]).isTrue();
        assertThat(captured[0]).as("--no-role-demote must disable roleDemote").isFalse();

        called[0] = false;
        captured[0] = false;
        CliTestFixture.run(capturing, "search", "OrderService", "--format", "json");
        assertThat(called[0]).isTrue();
        assertThat(captured[0]).as("absent flag ⇒ role demote ON (true)").isTrue();
    }

    @Test
    void cliThreadsCollapseMembersFlagIntoControls() throws Exception {
        boolean[] captured = {false};
        boolean[] called = {false};
        CliTestFixture.StubFacade capturing = new CliTestFixture.StubFacade() {
            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
                captured[0] = controls.collapseMembers();
                called[0] = true;
                return buildSearchResponse();
            }
        };

        CliTestFixture.run(capturing, "search", "OrderService", "--collapse-members", "--format", "json");
        assertThat(called[0]).isTrue();
        assertThat(captured[0]).as("--collapse-members must enable collapseMembers").isTrue();

        called[0] = false;
        captured[0] = true;
        CliTestFixture.run(capturing, "search", "OrderService", "--format", "json");
        assertThat(called[0]).isTrue();
        assertThat(captured[0]).as("absent flag ⇒ collapse OFF (false)").isFalse();
    }

    // ── Feature 311: --tie-break ─────────────────────────────────────────────────────────────────

    // FR-018: --tie-break is a VALUE-taking option threaded into the RetrievalControls that reach the
    // shared facade — the same path the MCP `tieBreak` parameter uses, and the same control name, so
    // the two surfaces cannot be given different vocabularies.
    @Test
    void cliThreadsTieBreakIntoControls() throws Exception {
        String[] captured = {"unset"};
        boolean[] called = {false};
        CliTestFixture.StubFacade capturing = new CliTestFixture.StubFacade() {
            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
                captured[0] = controls.tieBreak();
                called[0] = true;
                return buildSearchResponse();
            }
        };

        CliTestFixture.run(capturing, "search", "OrderService",
                "--tie-break", "alphabetical", "--format", "json");
        assertThat(called[0]).isTrue();
        assertThat(captured[0]).isEqualTo("alphabetical");

        CliTestFixture.run(capturing, "search", "OrderService",
                "--tie-break", "subject-coupling", "--format", "json");
        assertThat(captured[0]).isEqualTo("subject-coupling");

        captured[0] = "unset";
        CliTestFixture.run(capturing, "search", "OrderService", "--format", "json");
        assertThat(captured[0])
                .as("absent ⇒ unset (null), so the default rule applies when an appendix is produced")
                .isNull();
    }

    // FR-011: an unrecognised name is carried verbatim to the service, which resolves it to the
    // default and REPORTS what ran. The CLI must not validate — that would turn a typo into a failed
    // retrieval instead of a degraded ordering.
    @Test
    void cliDoesNotValidateTheTieBreakName() throws Exception {
        String[] captured = {"unset"};
        CliTestFixture.StubFacade capturing = new CliTestFixture.StubFacade() {
            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
                captured[0] = controls.tieBreak();
                return buildSearchResponse();
            }
        };

        CliTestFixture.Invocation inv = CliTestFixture.run(capturing, "search", "OrderService",
                "--tie-break", "no-such-rule", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        assertThat(captured[0]).isEqualTo("no-such-rule");
    }

    // ── Feature 364 (ROADMAP #90): --appendix-window ─────────────────────────────────────────────

    // The third named posture, and the same vocabulary on both surfaces: `appendixWindow` on MCP,
    // `--appendix-window` on the CLI, one control name reaching one shared facade.
    @Test
    void cliThreadsAppendixWindowIntoControls() throws Exception {
        String[] captured = {"unset"};
        boolean[] called = {false};
        CliTestFixture.StubFacade capturing = new CliTestFixture.StubFacade() {
            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
                captured[0] = controls.appendixWindow();
                called[0] = true;
                return buildSearchResponse();
            }
        };

        CliTestFixture.run(capturing, "search", "OrderService",
                "--appendix-window", "additive", "--format", "json");
        assertThat(called[0]).isTrue();
        assertThat(captured[0]).isEqualTo("additive");

        CliTestFixture.run(capturing, "search", "OrderService",
                "--appendix-window", "reserved", "--format", "json");
        assertThat(captured[0]).isEqualTo("reserved");

        captured[0] = "unset";
        CliTestFixture.run(capturing, "search", "OrderService", "--format", "json");
        assertThat(captured[0])
                .as("absent \u21d2 unset (null), so whatever AppendixWindows.DEFAULT_NAME names applies")
                .isNull();
    }

    // The CLI must not validate the window name, for the same reason it does not validate the
    // tie-break rule: an unrecognised name is a degraded PAGE, not a failed retrieval, and the
    // response reports which window actually ran.
    @Test
    void cliDoesNotValidateTheAppendixWindowName() throws Exception {
        String[] captured = {"unset"};
        CliTestFixture.StubFacade capturing = new CliTestFixture.StubFacade() {
            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
                captured[0] = controls.appendixWindow();
                return buildSearchResponse();
            }
        };

        CliTestFixture.Invocation inv = CliTestFixture.run(capturing, "search", "OrderService",
                "--appendix-window", "aditive", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        assertThat(captured[0]).isEqualTo("aditive");
    }

    // --appendix-window takes a VALUE. If it joined the valueless flags the parser would read
    // `additive` as a positional argument and the command would fail with "Unexpected argument" --
    // the trap JavaRetrievalCli already documents for its two siblings, pinned here for the third.
    @Test
    void appendixWindowIsParsedAsAValueOptionNotAValuelessFlag() throws Exception {
        CliTestFixture.StubFacade facade = facadeReturning(buildSearchResponse());

        CliTestFixture.Invocation ok = CliTestFixture.run(facade, "search", "OrderService",
                "--appendix-window", "additive", "--format", "json");
        assertThat(ok.exitCode()).isEqualTo(0);

        CliTestFixture.Invocation missingValue = CliTestFixture.run(facade, "search", "OrderService",
                "--appendix-window");
        assertThat(missingValue.exitCode()).isNotEqualTo(0);
    }

    // The three appendix postures are ORTHOGONAL, and a caller may set all three at once. Pinned
    // because the alternative design -- folding `additive` into appendixPlacement -- would have made
    // this combination inexpressible, and nothing else in the suite would have noticed.
    @Test
    void allThreeAppendixPosturesReachTheFacadeTogether() throws Exception {
        RetrievalControls[] captured = new RetrievalControls[1];
        CliTestFixture.StubFacade capturing = new CliTestFixture.StubFacade() {
            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
                captured[0] = controls;
                return buildSearchResponse();
            }
        };

        CliTestFixture.run(capturing, "search", "OrderService",
                "--appendix-placement", "trailing",
                "--tie-break", "alphabetical",
                "--appendix-window", "additive",
                "--format", "json");

        assertThat(captured[0].appendixPlacement()).isEqualTo("trailing");
        assertThat(captured[0].tieBreak()).isEqualTo("alphabetical");
        assertThat(captured[0].appendixWindow()).isEqualTo("additive");
    }

    // --tie-break takes a VALUE, so it must NOT be registered among the valueless flags. If it were,
    // the parser would treat `subject-coupling` as a positional argument and the command would fail
    // with "Unexpected argument" — the failure this pins. (Feature 310's plan made exactly this wrong
    // assumption about its sibling option.)
    @Test
    void tieBreakIsParsedAsAValueOptionNotAValuelessFlag() throws Exception {
        CliTestFixture.StubFacade facade = facadeReturning(buildSearchResponse());

        CliTestFixture.Invocation ok = CliTestFixture.run(facade, "search", "OrderService",
                "--tie-break", "subject-coupling", "--format", "json");
        assertThat(ok.exitCode()).isEqualTo(0);

        // ...and omitting the value is a real error, not a silently-true flag.
        CliTestFixture.Invocation missingValue = CliTestFixture.run(facade, "search", "OrderService",
                "--tie-break");
        assertThat(missingValue.exitCode()).isNotEqualTo(0);
    }

    // FR-018 / Constitution V: MCP and CLI are two thin surfaces over ONE service layer, so for the
    // same response the rendered payloads must be byte-identical under an explicit rule too.
    @Test
    void cliTieBreakResponseIsByteIdenticalToMcpPayload() throws Exception {
        AgentNavigationResponse<RankedResult> response = buildSearchResponse();
        String mcpExpected = ResponseJson.toJson(SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD));

        CliTestFixture.StubFacade facade = facadeReturning(response);
        CliTestFixture.Invocation inv = CliTestFixture.run(facade, "search", "OrderService",
                "--tie-break", "subject-coupling", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        assertThat(inv.stdout().trim()).isEqualTo(mcpExpected.trim());
    }

    // ── Feature 365 (ROADMAP #243): the DEFAULT flip, on both surfaces ────────────────────────────

    // T063 / contract F3. Both surfaces hand the shared facade the caller's RAW window string — the
    // literal null when unset (SearchArtifactsTool.java:164, JavaRetrievalCli.java:423), the typo
    // verbatim when misspelled — so ONE resolver (AppendixWindows.get) decides the served window for
    // both, and parity is the claim that the two inputs are identical and the resolver answers
    // `additive`. Rows and disclosure follow from that: identical controls into one service is the
    // same response, and the byte-identity cases above pin the rendering of it.
    @Test
    void bothSurfacesHandTheSameWindowInputToTheSameResolverAndItsAnswerIsTheNewDefault() throws Exception {
        RetrievalControls[] cli = new RetrievalControls[1];
        CliTestFixture.StubFacade capturing = new CliTestFixture.StubFacade() {
            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
                cli[0] = controls;
                return buildSearchResponse();
            }
        };
        CapturingRetrievalService mcpService = new CapturingRetrievalService(buildSearchResponse());
        SearchArtifactsTool mcp = new SearchArtifactsTool(new McpRetrievalFacade(mcpService));

        // (1) OMITTED on both surfaces.
        CliTestFixture.run(capturing, "search", "OrderService", "--format", "json");
        mcp.handle(Map.of("query", "OrderService"));
        assertThat(cli[0].appendixWindow())
                .as("both surfaces pass the caller's raw window, and neither substitutes a default")
                .isEqualTo(mcpService.lastControls.appendixWindow());
        assertThat(cli[0].appendixWindow()).isNull();
        assertThat(AppendixWindows.resolve(cli[0].appendixWindow()).name())
                .as("the shipped default, resolved through the one seam both surfaces reach")
                .isEqualTo("additive");

        // (2) UNRECOGNISED on both surfaces — the FR-014 fallback, reached identically.
        CliTestFixture.run(capturing, "search", "OrderService",
                "--appendix-window", "aditive", "--format", "json");
        mcp.handle(Map.of("query", "OrderService", "appendixWindow", "aditive"));
        assertThat(cli[0].appendixWindow()).isEqualTo("aditive")
                .isEqualTo(mcpService.lastControls.appendixWindow());
        assertThat(AppendixWindows.resolve(cli[0].appendixWindow()).name())
                .isEqualTo(AppendixWindows.resolve(mcpService.lastControls.appendixWindow()).name())
                .isEqualTo("additive");
    }

    // T063 / F3, second half: discoverability moves on BOTH surfaces or on neither. A default an agent
    // cannot read off the surface it calls is a default it will not use.
    @Test
    void bothSurfacesNameTheNewDefaultInTheirOwnDiscoverabilityText() throws Exception {
        String schemaDescription = appendixWindowSchemaDescription();
        assertThat(schemaDescription)
                .as("the MCP schema must name the shipped default")
                .contains("`additive` (the shipped default)")
                .doesNotContain("`reserved` (the shipped default)");

        String usage = CliTestFixture.run(facadeReturning(buildSearchResponse())).stderr();
        assertThat(usage)
                .as("the CLI usage text must name the same shipped default")
                .contains("--appendix-window")
                .contains("additive is the default");
    }

    // T063: the schema declares NO machine-readable default for this parameter, so the transport cannot
    // inject one of its own and drift from the served default the way graphExpand's Java default and
    // served default did. It also stays a described STRING, never an enum: an enum would reject a typo
    // at the transport, where every surface is required to resolve it instead (FR-014).
    @Test
    void theSchemaDeclaresNoTransportDefaultAndNoEnumForTheWindow() throws Exception {
        com.fasterxml.jackson.databind.JsonNode property = appendixWindowSchemaProperty();

        assertThat(property.has("default"))
                .as("a transport default would be a second default able to drift from the served one")
                .isFalse();
        assertThat(property.has("enum")).isFalse();
        assertThat(property.path("type").asText()).isEqualTo("string");
    }

    // T064 / FR-017: the prior behaviour stays REQUESTABLE on both surfaces. A default whose prior
    // behaviour becomes unrequestable is not a default change. The runtime half — that `reserved` still
    // serves exactly today's page — lives in AppendixWindowServiceTest, which has a real index.
    @Test
    void reservedStaysExplicitlyRequestableOnBothSurfaces() throws Exception {
        RetrievalControls[] cli = new RetrievalControls[1];
        CliTestFixture.StubFacade capturing = new CliTestFixture.StubFacade() {
            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
                cli[0] = controls;
                return buildSearchResponse();
            }
        };
        CapturingRetrievalService mcpService = new CapturingRetrievalService(buildSearchResponse());
        SearchArtifactsTool mcp = new SearchArtifactsTool(new McpRetrievalFacade(mcpService));

        CliTestFixture.Invocation inv = CliTestFixture.run(capturing, "search", "OrderService",
                "--appendix-window", "reserved", "--format", "json");
        mcp.handle(Map.of("query", "OrderService", "appendixWindow", "reserved"));

        assertThat(inv.exitCode()).isEqualTo(0);
        assertThat(cli[0].appendixWindow()).isEqualTo("reserved")
                .isEqualTo(mcpService.lastControls.appendixWindow());
        // ...and it still names a REAL window, distinct from the one the default now selects.
        assertThat(AppendixWindows.resolve("reserved").name()).isEqualTo("reserved");
        assertThat(AppendixWindows.resolve("reserved").name())
                .as("if these coincided, `reserved` would have become unrequestable")
                .isNotEqualTo(AppendixWindows.resolve(null).name());
        // Both surfaces still ADVERTISE it, so it is discoverable as well as reachable.
        assertThat(appendixWindowSchemaDescription()).contains("`reserved`");
        assertThat(CliTestFixture.run(facadeReturning(buildSearchResponse())).stderr())
                .contains("--appendix-window reserved|additive");
    }

    private static com.fasterxml.jackson.databind.JsonNode appendixWindowSchemaProperty() throws Exception {
        try (java.io.InputStream in = SearchArtifactsTool.class.getClassLoader()
                .getResourceAsStream("mcp/tools/search_artifacts.schema.json")) {
            assertThat(in).as("the shipped search_artifacts schema must be on the classpath").isNotNull();
            com.fasterxml.jackson.databind.JsonNode property =
                    new com.fasterxml.jackson.databind.ObjectMapper().readTree(in)
                            .path("inputSchema").path("properties").path("appendixWindow");
            // Anti-vacuity: every assertion below is a `has(...)` or a `path(...)` on this node, and
            // all of them pass trivially on a MISSING node. The path is pinned here, once.
            assertThat(property.isObject())
                    .as("inputSchema.properties.appendixWindow must exist in the shipped schema")
                    .isTrue();
            return property;
        }
    }

    private static String appendixWindowSchemaDescription() throws Exception {
        return appendixWindowSchemaProperty().path("description").asText();
    }

    /** T063: the MCP half of the parity pair — captures the controls the tool builds. */
    private static final class CapturingRetrievalService
            extends io.effective.retrieval.core.runtime.service.RetrievalService {
        private final AgentNavigationResponse<RankedResult> response;
        private RetrievalControls lastControls;

        private CapturingRetrievalService(AgentNavigationResponse<RankedResult> response) {
            this.response = response;
        }

        @Override
        public AgentNavigationResponse<RankedResult> searchArtifactsForAgent(
                String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
            return searchArtifactsForAgent(query, kindFilter, moduleFilter, controls, null, false);
        }

        @Override
        public AgentNavigationResponse<RankedResult> searchArtifactsForAgent(
                String query, String kindFilter, String moduleFilter, RetrievalControls controls,
                String cursor) {
            return searchArtifactsForAgent(query, kindFilter, moduleFilter, controls, cursor, false);
        }

        @Override
        public AgentNavigationResponse<RankedResult> searchArtifactsForAgent(
                String query, String kindFilter, String moduleFilter, RetrievalControls controls,
                String cursor, boolean invalidTestScope) {
            return searchArtifactsForAgent(query, kindFilter, moduleFilter, controls, cursor,
                    invalidTestScope, false, false);
        }

        @Override
        public AgentNavigationResponse<RankedResult> searchArtifactsForAgent(
                String query, String kindFilter, String moduleFilter, RetrievalControls controls,
                String cursor, boolean invalidTestScope, boolean invalidMinConfidence,
                boolean invalidPhase) {
            lastControls = controls;
            return response;
        }
    }

    // ── Feature 310: --appendix-placement (T030/T031) ────────────────────────────────────────────

    // FR-016: --appendix-placement is a VALUE-taking option, threaded into the RetrievalControls that
    // reach the shared facade — the same path the MCP `appendixPlacement` parameter uses.
    @Test
    void cliThreadsAppendixPlacementIntoControls() throws Exception {
        String[] captured = {"unset"};
        boolean[] called = {false};
        CliTestFixture.StubFacade capturing = new CliTestFixture.StubFacade() {
            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
                captured[0] = controls.appendixPlacement();
                called[0] = true;
                return buildSearchResponse();
            }
        };

        CliTestFixture.run(capturing, "search", "OrderService",
                "--appendix-placement", "trailing", "--format", "json");
        assertThat(called[0]).isTrue();
        assertThat(captured[0]).isEqualTo("trailing");

        CliTestFixture.run(capturing, "search", "OrderService",
                "--appendix-placement", "reserved-budget", "--format", "json");
        assertThat(captured[0]).isEqualTo("reserved-budget");

        captured[0] = "unset";
        CliTestFixture.run(capturing, "search", "OrderService", "--format", "json");
        assertThat(captured[0])
                .as("absent ⇒ unset (null), so the default strategy applies when expansion is on")
                .isNull();
    }

    // FR-018: an unrecognised name is carried verbatim to the service, which resolves it to the
    // default and REPORTS what ran. The CLI must not validate — that would turn a typo into a failed
    // retrieval instead of a degraded ordering.
    @Test
    void cliDoesNotValidateTheAppendixPlacementName() throws Exception {
        String[] captured = {"unset"};
        CliTestFixture.StubFacade capturing = new CliTestFixture.StubFacade() {
            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
                captured[0] = controls.appendixPlacement();
                return buildSearchResponse();
            }
        };

        CliTestFixture.Invocation inv = CliTestFixture.run(capturing, "search", "OrderService",
                "--appendix-placement", "no-such-strategy", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        assertThat(captured[0]).isEqualTo("no-such-strategy");
    }

    // FR-015a: --appendix-placement takes a VALUE, so it must NOT be registered among the valueless
    // flags. If it were, the parser would treat `reserved-budget` as a positional argument and the
    // command would fail with "Unexpected argument" — the failure this pins.
    @Test
    void appendixPlacementIsParsedAsAValueOptionNotAValuelessFlag() throws Exception {
        CliTestFixture.StubFacade facade = facadeReturning(buildSearchResponse());

        CliTestFixture.Invocation ok = CliTestFixture.run(facade, "search", "OrderService",
                "--appendix-placement", "reserved-budget", "--format", "json");
        assertThat(ok.exitCode()).isEqualTo(0);

        // ...and omitting the value is a real error, not a silently-true flag.
        CliTestFixture.Invocation missingValue = CliTestFixture.run(facade, "search", "OrderService",
                "--appendix-placement");
        assertThat(missingValue.exitCode()).isNotEqualTo(0);
    }

    // FR-016 / Constitution V: MCP and CLI are two thin surfaces over ONE service layer, so for the
    // same response the rendered payloads must be byte-identical under an explicit placement too.
    @Test
    void cliAppendixPlacementResponseIsByteIdenticalToMcpPayload() throws Exception {
        AgentNavigationResponse<RankedResult> response = buildSearchResponse();
        String mcpExpected = ResponseJson.toJson(SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD));

        CliTestFixture.StubFacade facade = facadeReturning(response);
        CliTestFixture.Invocation inv = CliTestFixture.run(facade, "search", "OrderService",
                "--appendix-placement", "trailing", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        assertThat(inv.stdout().stripTrailing()).isEqualTo(mcpExpected.stripTrailing());
    }

    // Feature 280 (T028/T029): the bare valueless --graph-expand flag parses (exit 0).
    @Test
    void cliSearchAcceptsBareGraphExpandFlag() throws Exception {
        AgentNavigationResponse<RankedResult> response = buildSearchResponse();
        CliTestFixture.StubFacade facade = facadeReturning(response);
        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "search", "OrderService", "--graph-expand", "--format", "json");
        assertThat(inv.exitCode()).isEqualTo(0);
    }

    // Feature 280 (FR-019a): --graph-expand must be THREADED into the RetrievalControls reaching the shared
    // facade path (the SAME path the MCP tool uses) — true with the flag, false without.
    @Test
    void cliThreadsGraphExpandFlagIntoControls() throws Exception {
        boolean[] captured = {false};
        boolean[] called = {false};
        CliTestFixture.StubFacade capturing = new CliTestFixture.StubFacade() {
            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
                captured[0] = controls.graphExpand();
                called[0] = true;
                return buildSearchResponse();
            }
        };

        CliTestFixture.run(capturing, "search", "OrderService", "--graph-expand", "--format", "json");
        assertThat(called[0]).isTrue();
        assertThat(captured[0]).as("--graph-expand must set controls.graphExpand").isTrue();

        // Feature 314 (ROADMAP #105): the default flipped to ON. All THREE forms are pinned, because
        // FR-028's point is that the surface must still be able to express BOTH postures — a flag
        // with only an on-form cannot turn off a default that is now on.
        called[0] = false;
        captured[0] = false;
        CliTestFixture.run(capturing, "search", "OrderService", "--format", "json");
        assertThat(called[0]).isTrue();
        assertThat(captured[0])
                .as("absent flag ⇒ graph expansion ON (the shipped default since feature 314)").isTrue();

        called[0] = false;
        captured[0] = true;
        CliTestFixture.run(capturing, "search", "OrderService", "--no-graph-expand", "--format", "json");
        assertThat(called[0]).isTrue();
        assertThat(captured[0])
                .as("--no-graph-expand must turn the appendix off (FR-028)").isFalse();
    }

    // Feature 314 (RC-003): the MCP advertised default and the CLI default must AGREE. Divergence
    // between the two surfaces is a contract problem under the MCP/CLI rider, and it is exactly why
    // feature 313 excluded a per-tool default in writing.
    @Test
    void theCliDefaultAgreesWithTheAdvertisedMcpSchemaDefault() throws Exception {
        boolean[] captured = {false};
        CliTestFixture.StubFacade capturing = new CliTestFixture.StubFacade() {
            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
                captured[0] = controls.graphExpand();
                return buildSearchResponse();
            }
        };
        CliTestFixture.run(capturing, "search", "OrderService", "--format", "json");

        com.fasterxml.jackson.databind.JsonNode schema = new com.fasterxml.jackson.databind.ObjectMapper()
                .readTree(getClass().getClassLoader()
                        .getResourceAsStream("mcp/tools/search_artifacts.schema.json"));
        com.fasterxml.jackson.databind.JsonNode declared =
                schema.path("inputSchema").path("properties").path("graphExpand").path("default");

        assertThat(declared.isBoolean())
                .as("the schema must declare a boolean default for graphExpand").isTrue();
        assertThat(captured[0])
                .as("the CLI's omission behaviour must equal the MCP's ADVERTISED default (RC-003)")
                .isEqualTo(declared.booleanValue());
    }

    // Feature 314 (flip-surfaces.md §E): the LIBRARY default deliberately stays `false`. Sixteen
    // internal call sites use RetrievalControls.defaults(), among them composite tools that do not
    // accept graphExpand at all and which feature 313 excluded from the posture question IN WRITING;
    // and the blast-radius census that fed the decision rule measured the three SERVED surfaces and
    // nothing else. Pinned here so the divergence is a recorded decision rather than a latent
    // surprise, and so a later flip of the record is a deliberate act with a failing test in front
    // of it.
    @Test
    void theLibraryDefaultIsDeliberatelyStillOffAndIsNotOneOfTheFlippedSurfaces() {
        assertThat(RetrievalControls.defaults().graphExpand())
                .as("RetrievalControls.defaults() is the LIBRARY default and is out of feature 314's "
                        + "measured scope — see specs/314-graph-expansion-latency/flip-surfaces.md §E")
                .isFalse();
    }

    // Feature 280 (FR-019a): for the SAME graphExpand flag value, the CLI render path produces a payload
    // byte-identical to the MCP payload for the same response (one service layer, two thin surfaces).
    @Test
    void cliGraphExpandResponseIsByteIdenticalToMcpPayload() throws Exception {
        AgentNavigationResponse<RankedResult> response = buildSearchResponse();
        String mcpExpected = ResponseJson.toJson(SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD));

        CliTestFixture.StubFacade facade = facadeReturning(response);
        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "search", "OrderService", "--graph-expand", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        assertThat(inv.stdout().stripTrailing())
                .as("CLI --graph-expand search JSON must be byte-identical to MCP payload")
                .isEqualTo(mcpExpected);
    }

    // Feature 299 (T011): the bare valueless --subject-seed flag parses (exit 0).
    @Test
    void cliSearchAcceptsBareSubjectSeedFlag() throws Exception {
        AgentNavigationResponse<RankedResult> response = buildSearchResponse();
        CliTestFixture.StubFacade facade = facadeReturning(response);
        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "search", "OrderService", "--subject-seed", "--format", "json");
        assertThat(inv.exitCode()).isEqualTo(0);
    }

    // Feature 299 (T011): --subject-seed must be THREADED into the RetrievalControls reaching the shared
    // facade path — the SAME service state the MCP subjectSeed=true input produces (equivalence).
    @Test
    void cliThreadsSubjectSeedFlagIntoControls() throws Exception {
        boolean[] captured = {false};
        boolean[] called = {false};
        CliTestFixture.StubFacade capturing = new CliTestFixture.StubFacade() {
            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
                captured[0] = controls.subjectSeed();
                called[0] = true;
                return buildSearchResponse();
            }
        };

        CliTestFixture.run(capturing, "search", "OrderService", "--subject-seed", "--format", "json");
        assertThat(called[0]).isTrue();
        assertThat(captured[0]).as("--subject-seed remains accepted and still means ON").isTrue();

        // Feature 319 (ROADMAP #85): all three forms are pinned, because a default flip is only safe
        // if the posture it replaces is still expressible. The negation is the load-bearing one — a
        // control whose only flag turns it on cannot ask for the old behaviour once on is the default.
        called[0] = false;
        captured[0] = false;
        CliTestFixture.run(capturing, "search", "OrderService", "--format", "json");
        assertThat(called[0]).isTrue();
        assertThat(captured[0]).as("absent flag ⇒ subject seeding ON (the feature 319 default)").isTrue();

        called[0] = false;
        captured[0] = true;
        CliTestFixture.run(capturing, "search", "OrderService", "--no-subject-seed", "--format", "json");
        assertThat(called[0]).isTrue();
        assertThat(captured[0])
                .as("--no-subject-seed ⇒ OFF; without this the pre-flip posture would be unreachable "
                        + "from the CLI at all")
                .isFalse();

        // Feature 319: and it must be DISCOVERABLE, not merely accepted. A negation an agent cannot
        // find in the usage text is only half a control surface — the diff gate raised exactly this,
        // and the usage line turned out never to have mentioned `--no-graph-expand` either.
        CliTestFixture.Invocation usage = CliTestFixture.run(capturing, "search");
        assertThat(usage.stderr())
                .as("the search usage text must advertise the negation of every default-ON control")
                .contains("--no-subject-seed")
                .contains("--no-graph-expand");
    }

    @Test
    void cliSubjectSeedResponseIsByteIdenticalToMcpPayload() throws Exception {
        AgentNavigationResponse<RankedResult> response = buildSearchResponse();
        String mcpExpected = ResponseJson.toJson(SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD));

        CliTestFixture.StubFacade facade = facadeReturning(response);
        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "search", "OrderService", "--subject-seed", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        assertThat(inv.stdout().stripTrailing())
                .as("CLI --subject-seed search JSON must be byte-identical to MCP payload")
                .isEqualTo(mcpExpected);
    }

    // Feature 309 (S2/S3): the bare valueless --member-seed flag parses, threads into the controls the
    // shared facade sees, and yields a payload byte-identical to the MCP one.
    @Test
    void cliSearchAcceptsBareMemberSeedFlag() throws Exception {
        AgentNavigationResponse<RankedResult> response = buildSearchResponse();
        CliTestFixture.StubFacade facade = facadeReturning(response);
        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "search", "OrderService", "--member-seed", "--format", "json");
        assertThat(inv.exitCode()).isEqualTo(0);
    }

    @Test
    void cliThreadsSubjectAnchorFlagIntoControls() throws Exception {
        // Feature 402 (FR-003): --subject-anchor sets controls.subjectAnchor and nothing else; absent ⇒
        // false; it never implies subject seeding (pinned with --no-subject-seed in the same invocation,
        // the 319 re-expression of the invariant now that subjectSeed is on by default).
        boolean[] captured = {false};
        boolean[] subjectSeedCaptured = {true};
        boolean[] called = {false};
        CliTestFixture.StubFacade capturing = new CliTestFixture.StubFacade() {
            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
                captured[0] = controls.subjectAnchor();
                subjectSeedCaptured[0] = controls.subjectSeed();
                called[0] = true;
                return buildSearchResponse();
            }
        };

        CliTestFixture.Invocation inv = CliTestFixture.run(capturing, "search", "OrderService",
                "--subject-anchor", "--format", "json");
        assertThat(inv.exitCode()).isEqualTo(0);
        assertThat(called[0]).isTrue();
        assertThat(captured[0]).as("--subject-anchor must set controls.subjectAnchor").isTrue();

        CliTestFixture.run(capturing, "search", "OrderService", "--subject-anchor", "--no-subject-seed",
                "--format", "json");
        assertThat(captured[0]).isTrue();
        assertThat(subjectSeedCaptured[0]).as("--subject-anchor must not imply --subject-seed").isFalse();

        // Feature 483 Stage 2 (482 FR-009): absent ⇒ ON; --no-subject-anchor is the only way to ask
        // for the pre-flip posture, and --subject-anchor is a no-op affirmation of the default.
        captured[0] = false;
        CliTestFixture.run(capturing, "search", "OrderService", "--format", "json");
        assertThat(captured[0]).as("absent ⇒ subjectAnchor ON since 483").isTrue();

        CliTestFixture.run(capturing, "search", "OrderService", "--no-subject-anchor", "--format", "json");
        assertThat(captured[0]).as("--no-subject-anchor ⇒ OFF").isFalse();

        CliTestFixture.Invocation both = CliTestFixture.run(capturing, "search", "OrderService",
                "--no-subject-anchor", "--subject-anchor", "--format", "json");
        assertThat(both.exitCode()).isEqualTo(0);
        assertThat(captured[0]).as("--subject-anchor is a no-op, so the negation still wins").isFalse();
    }

    @Test
    void cliThreadsMemberSeedFlagIntoControls() throws Exception {
        boolean[] captured = {false};
        boolean[] subjectSeedCaptured = {true};
        boolean[] called = {false};
        CliTestFixture.StubFacade capturing = new CliTestFixture.StubFacade() {
            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
                captured[0] = controls.memberSeed();
                subjectSeedCaptured[0] = controls.subjectSeed();
                called[0] = true;
                return buildSearchResponse();
            }
        };

        CliTestFixture.run(capturing, "search", "OrderService", "--member-seed", "--format", "json");
        assertThat(called[0]).isTrue();
        assertThat(captured[0]).as("--member-seed must set controls.memberSeed").isTrue();

        // Feature 319: re-expressed, not deleted. The invariant is that `--member-seed` does not SET
        // subject seeding; "absent means false" used to show that for free, and now that absent means
        // true the only way to still see it is to pin the negation in the same invocation. Asserting
        // against the new default here would have turned a real invariant into a tautology.
        CliTestFixture.run(capturing, "search", "OrderService", "--member-seed", "--no-subject-seed",
                "--format", "json");
        assertThat(captured[0]).as("--member-seed must set controls.memberSeed").isTrue();
        assertThat(subjectSeedCaptured[0])
                .as("--member-seed must not silently imply --subject-seed").isFalse();

        called[0] = false;
        captured[0] = true;
        CliTestFixture.run(capturing, "search", "OrderService", "--format", "json");
        assertThat(called[0]).isTrue();
        assertThat(captured[0]).as("absent flag ⇒ member seeding OFF (false)").isFalse();
    }

    @Test
    void cliMemberSeedResponseIsByteIdenticalToMcpPayload() throws Exception {
        AgentNavigationResponse<RankedResult> response = buildSearchResponse();
        String mcpExpected = ResponseJson.toJson(SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD));

        CliTestFixture.StubFacade facade = facadeReturning(response);
        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "search", "OrderService", "--member-seed", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        assertThat(inv.stdout().stripTrailing())
                .as("CLI --member-seed search JSON must be byte-identical to MCP payload")
                .isEqualTo(mcpExpected);
    }

    // ---- T023: CLI --path comma-splits into pathFilter + parity (091b) ------------------------

    @Test
    void cliPathOptionCommaSplitsIntoPathFilter() throws Exception {
        // SC-004 parity: --path=**/service/** threads pathFilter into the controls.
        java.util.Set<String> capturedPath = new java.util.LinkedHashSet<>();
        boolean[] called = {false};
        CliTestFixture.StubFacade capturing = new CliTestFixture.StubFacade() {
            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
                capturedPath.addAll(controls.queryFilters().pathFilter());
                called[0] = true;
                return buildSearchResponse();
            }
        };

        CliTestFixture.run(capturing, "search", "OrderService", "--path", "**/service/**", "--format", "json");
        assertThat(called[0]).isTrue();
        assertThat(capturedPath).containsExactly("**/service/**");
    }

    @Test
    void cliPathOptionCommaSplitsMultipleGlobs() throws Exception {
        java.util.Set<String> capturedPath = new java.util.LinkedHashSet<>();
        CliTestFixture.StubFacade capturing = new CliTestFixture.StubFacade() {
            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
                capturedPath.addAll(controls.queryFilters().pathFilter());
                return buildSearchResponse();
            }
        };

        CliTestFixture.run(capturing, "search", "OrderService",
                "--path", "**/service/**,**/repo/**", "--format", "json");
        assertThat(capturedPath).containsExactlyInAnyOrder("**/service/**", "**/repo/**");
    }

    @Test
    void cliAbsentPathOptionLeavesPathFilterEmpty() throws Exception {
        java.util.Set<String> capturedPath = new java.util.LinkedHashSet<>();
        CliTestFixture.StubFacade capturing = new CliTestFixture.StubFacade() {
            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
                capturedPath.addAll(controls.queryFilters().pathFilter());
                return buildSearchResponse();
            }
        };

        CliTestFixture.run(capturing, "search", "OrderService", "--format", "json");
        assertThat(capturedPath).isEmpty();
    }

    @Test
    void cliPathFilterParityWithMcp() throws Exception {
        // SC-004: for a representative glob, CLI and MCP produce identical result envelopes.
        AgentNavigationResponse<RankedResult> response = buildSearchResponse();
        String mcpExpected = ResponseJson.toJson(
                SearchArtifactsTool.toPayload(response, DetailLevel.STANDARD));

        CliTestFixture.StubFacade facade = facadeReturning(response);
        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "search", "OrderService", "--path", "**/service/**", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        assertThat(inv.stdout().stripTrailing())
                .as("CLI with --path filter must produce byte-identical JSON to MCP")
                .isEqualTo(mcpExpected);
    }

    // --- helpers ---

    private static int countOccurrences(String haystack, String needle) {
        int count = 0;
        int i = 0;
        while ((i = haystack.indexOf(needle, i)) >= 0) {
            count++;
            i += needle.length();
        }
        return count;
    }

    private static AgentNavigationResponse<RankedResult> buildSearchResponseWithCursor() {
        AgentNavigationResponse<RankedResult> base = buildSearchResponse();
        String cursor = "paginate-cursor-001";
        ContinuationMetadata continuation = new ContinuationMetadata(cursor, 1,
                "search 'OrderService' --cursor <pageInfo.cursor>", List.of("raise min_score"), true, List.of());
        PageInfo pageInfo = new PageInfo(9, 1, true, 8, cursor, 512, 128);
        return new AgentNavigationResponse<>(
                base.generationId(), base.data(), base.summary(), base.followupHandles(),
                false, 512, continuation, List.of(),
                base.responseConfidence(), List.of(), pageInfo);
    }

    // Feature 144: a CONTENT-phase result must serialize byte-identically across CLI and MCP, including
    // the new matchPhase=CONTENT and matchedFields=["contentToken"] evidence basis (FR-009/SC-005).
    @Test
    void cliContentMatchIsByteIdenticalToMcpPayload() throws Exception {
        AgentNavigationResponse<RankedResult> response = buildContentSearchResponse();
        String mcpExpected = ResponseJson.toJson(SearchArtifactsTool.toPayload(response, DetailLevel.FULL));

        CliTestFixture.StubFacade facade = facadeReturning(response);
        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "search", "global_property", "--detailLevel", "full", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        assertThat(inv.stdout().stripTrailing())
                .as("CLI CONTENT-phase search JSON must be byte-identical to MCP payload")
                .isEqualTo(mcpExpected);
        // Guard against a silent drop that would make the parity check vacuous.
        assertThat(mcpExpected).contains("CONTENT").contains("contentToken");
    }

    private static AgentNavigationResponse<RankedResult> buildContentSearchResponse() {
        SourceLocation loc = new SourceLocation("src/db/changelog.xml", 3, 3,
                RangePrecision.DECLARATION_LINE, CoordinateSource.PRIMARY_EVIDENCE);
        RankedResult r = new RankedResult(
                "liquibase.changeset:db::adam:add-gp", "liquibase.changeset:db::adam:add-gp",
                "adam:add-gp", "db/changelog.xml::adam:add-gp",
                MatchPhase.CONTENT, 1, 1.0,
                List.of("contentToken"),
                "src/db/changelog.xml:L3",
                true, "Deterministic structured-content token match", Confidence.EXACT,
                List.of("global_property"),
                "liquibase.changeset", "db", ModuleSource.DECLARED, loc);
        return new AgentNavigationResponse<>(
                "gen-parity-144", List.of(r), "1 result(s)",
                List.of("liquibase.changeset:db::adam:add-gp"), false, 512, null, List.of(),
                ResponseConfidenceCalculator.fromRankedResults(List.of(r)));
    }

    private static AgentNavigationResponse<RankedResult> buildSearchResponse() {
        // Feature 127: include the new location/kind/module/moduleSource fields for parity coverage
        SourceLocation loc = new SourceLocation(
                "src/main/java/com/example/OrderService.java", 1, 50,
                RangePrecision.ARTIFACT_RANGE, CoordinateSource.PRIMARY_EVIDENCE);
        RankedResult r = new RankedResult(
                CliTestFixture.KNOWN_ARTIFACT_ID, CliTestFixture.KNOWN_ARTIFACT_ID,
                "OrderService", "com.example.OrderService",
                MatchPhase.EXACT, 1, 0.95,
                List.of("qualifiedName", "name"),
                "src/main/java/com/example/OrderService.java:L1-L50",
                true, "Exact qualified-name match", Confidence.EXACT, List.of(),
                "java.class", "api", ModuleSource.DECLARED, loc);
        return new AgentNavigationResponse<>(
                "gen-parity-1", List.of(r), "1 result(s)",
                List.of(CliTestFixture.KNOWN_ARTIFACT_ID), false, 512, null, List.of(),
                ResponseConfidenceCalculator.fromRankedResults(List.of(r)));
    }

    private static CliTestFixture.StubFacade facadeReturning(AgentNavigationResponse<RankedResult> response) {
        return new CliTestFixture.StubFacade() {
            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter, RetrievalControls controls) {
                return response;
            }

            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter,
                    RetrievalControls controls, String cursor) {
                return response;
            }

            @Override
            public AgentNavigationResponse<RankedResult> searchForAgent(
                    String query, String kindFilter, String moduleFilter,
                    RetrievalControls controls, String cursor, boolean invalidTestScope) {
                return response;
            }
        };
    }
}
