package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.AgentNavigationResponse;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.CoordinateSource;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.ModuleSource;
import io.effective.retrieval.core.api.model.DetailLevel;
import io.effective.retrieval.core.api.model.RangePrecision;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.ResponseConfidenceCalculator;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.api.model.SourceLocation;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 130 US1 (T019): {@code search --format json} (CLI) and {@code search_artifacts} (MCP)
 * emit byte-identical compacted payloads for equivalent input — now verified through the
 * compact-specific paths: a large homogeneous page that triggers {@code dataDefaults} hoisting and
 * a mixed-kind page that exercises Rule 2a (qualifiedName omitted for java.method, retained for
 * spring.bean). Both surfaces route through the single {@link ResponseJson} choke point, so the
 * expected MCP bytes are {@code ResponseJson.toJson(toPayload(...))}.
 */
class SearchJsonParityTest {

    @Test
    void largePageParityIncludingDataDefaults() {
        List<RankedResult> results = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            results.add(javaMethod(i));
        }
        assertCliMatchesMcp(results, DetailLevel.STANDARD, "standard");
        assertCliMatchesMcp(results, DetailLevel.FULL, "full");
    }

    @Test
    void mixedKindPageParityIncludingRule2aQualifiedName() {
        List<RankedResult> results = List.of(javaMethod(1), springBean(2));
        assertCliMatchesMcp(results, DetailLevel.STANDARD, "standard");
        assertCliMatchesMcp(results, DetailLevel.FULL, "full");
    }

    private void assertCliMatchesMcp(List<RankedResult> results, DetailLevel projection, String flag) {
        AgentNavigationResponse<RankedResult> response = response(results);
        String mcpExpected = ResponseJson.toJson(SearchArtifactsTool.toPayload(response, projection));

        CliTestFixture.Invocation inv = CliTestFixture.run(facadeReturning(response),
                "search", "patient", "--detailLevel", flag, "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        assertThat(inv.stdout().stripTrailing())
                .as("CLI %s search JSON must be byte-identical to the compacted MCP payload", flag)
                .isEqualTo(mcpExpected);
    }

    // ====== fixtures ======

    private static RankedResult javaMethod(int rank) {
        SourceLocation loc = new SourceLocation(
                "api/src/main/java/org/openmrs/api/impl/PatientServiceImpl.java", 128, 145,
                RangePrecision.ARTIFACT_RANGE, CoordinateSource.PRIMARY_EVIDENCE);
        String id = "java.method:org.openmrs.api.impl.PatientServiceImpl#savePatient" + rank + "(Patient)";
        return new RankedResult(
                id, id, "savePatient", "org.openmrs.api.impl.PatientServiceImpl#savePatient" + rank + "(Patient)",
                MatchPhase.EXACT, rank, 0.98, List.of("name"),
                "api/src/main/java/org/openmrs/api/impl/PatientServiceImpl.java",
                true, "Exact qualified-name match", Confidence.EXACT,
                List.of("savePatient"), "java.method", "api", ModuleSource.DECLARED, loc);
    }

    private static RankedResult springBean(int rank) {
        SourceLocation loc = new SourceLocation(
                "api/src/main/java/org/openmrs/api/PatientService.java", 10, 10,
                RangePrecision.DECLARATION_LINE, CoordinateSource.PRIMARY_EVIDENCE);
        return new RankedResult(
                "spring.bean:patientService", "spring.bean:patientService", "patientService",
                "org.openmrs.api.PatientService",
                MatchPhase.EXACT, rank, 0.92, List.of("name"),
                "api/src/main/java/org/openmrs/api/PatientService.java",
                true, "Bean id match", Confidence.EXACT,
                List.of("patientService"), "spring.bean", "api", ModuleSource.DECLARED, loc);
    }

    private static AgentNavigationResponse<RankedResult> response(List<RankedResult> results) {
        List<String> ids = results.stream().map(RankedResult::id).toList();
        return new AgentNavigationResponse<>(
                "generation-parity", results, results.size() + " result(s)",
                ids, false, 512, null, List.of(),
                ResponseConfidenceCalculator.fromRankedResults(results));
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
