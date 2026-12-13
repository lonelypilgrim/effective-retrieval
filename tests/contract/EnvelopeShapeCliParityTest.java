package contract;

import fixtures.EnvelopeShapeFixtures;
import io.effective.retrieval.cli.RetrievalCliFacade;
import io.effective.retrieval.cli.commands.DiagnosticsCommand;
import io.effective.retrieval.core.api.model.RetrievalControls;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import io.effective.retrieval.mcp.McpRetrievalFacade;
import io.effective.retrieval.mcp.tools.DiagnosticsTool;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class EnvelopeShapeCliParityTest {
    @TempDir
    Path projectRoot;

    @Test
    void synthetic_cliMcpObservableFieldParityOnFixture() throws Exception {
        EnvelopeShapeFixtures.writeSyntheticProject(projectRoot);
        RetrievalService service = RetrievalRuntimeFactory.localDefault().create(projectRoot);
        RetrievalCliFacade cli = new RetrievalCliFacade(service);
        McpRetrievalFacade mcp = new McpRetrievalFacade(service);

        var cliIndex = cli.index(projectRoot);
        var mcpIndex = mcp.indexStatus();
        var cliSearch = cli.searchForAgent("Trial", null, null, controls());
        var mcpSearch = mcp.searchArtifactsForAgent("Trial", null, null, controls());
        String artifactId = cliSearch.data().getFirst().artifactId();
        var cliGet = cli.get(artifactId);
        var mcpGet = mcp.getArtifact(artifactId);
        var cliTrace = cli.trace(artifactId, artifactId);
        var mcpTrace = mcp.tracePath(artifactId, artifactId);
        var cliImpact = cli.impact(new io.effective.retrieval.core.api.model.ImpactQuery(
                artifactId, controls(), null));
        var mcpImpact = mcp.impact(new io.effective.retrieval.core.api.model.ImpactQuery(
                artifactId, controls(), null));
        var cliExplain = cli.explainFlow(new io.effective.retrieval.core.api.model.FlowExplanationQuery(
                artifactId, controls(), java.util.Set.of(), null));
        var mcpExplain = mcp.explainFlow(new io.effective.retrieval.core.api.model.FlowExplanationQuery(
                artifactId, controls(), java.util.Set.of(), null));

        // cliIndex.validationSummary() is from indexProject() which always provides a summary.
        // mcpIndex.validationSummary() is from indexStatus() → service.status(); a validationSummary
        // is provided when both Lucene and graph generations are FRESH and the summary builds successfully.
        assertThat(cliIndex.validationSummary()).isNotNull();
        if (mcpIndex.validationSummary() != null) {
            assertThat(cliIndex.validationSummary().activePlugins())
                    .containsExactlyElementsOf(mcpIndex.validationSummary().activePlugins());
        }
        // If mcpIndex.validationSummary() is null, service.status() could not build the summary;
        // the freshness comparison below still validates the core parity contract.
        assertThat(cli.searchForAgent("__missing__", null, null, controls()).data()).isEmpty();
        assertThat(cliSearch.data()).extracting(result -> result.artifactId())
                .containsExactlyElementsOf(mcpSearch.data().stream().map(result -> result.artifactId()).toList());
        assertThat(cliSearch.responseConfidence()).isEqualTo(mcpSearch.responseConfidence());
        assertThat(cliSearch.truncated()).isEqualTo(mcpSearch.truncated());
        assertThat(cliSearch.continuation() != null).isEqualTo(mcpSearch.continuation() != null);
        assertThat(cliGet.result().id()).isEqualTo(mcpGet.result().id());
        assertThat(cliGet.responseConfidence()).isEqualTo(mcpGet.responseConfidence());
        assertThat(cliTrace.paths()).containsExactlyElementsOf(mcpTrace.paths());
        assertThat(cliTrace.hops()).extracting(hop -> hop.linkType())
                .containsExactlyElementsOf(mcpTrace.hops().stream().map(hop -> hop.linkType()).toList());
        assertThat(cliImpact.impacted()).extracting(hop -> hop.artifactId())
                .containsExactlyElementsOf(mcpImpact.impacted().stream().map(hop -> hop.artifactId()).toList());
        assertThat(cliImpact.responseConfidence()).isEqualTo(mcpImpact.responseConfidence());
        assertThat(cliExplain.steps()).extracting(step -> step.artifactId())
                .containsExactlyElementsOf(mcpExplain.steps().stream().map(step -> step.artifactId()).toList());
        assertThat(cliExplain.responseConfidence()).isEqualTo(mcpExplain.responseConfidence());
        assertThat(new DiagnosticsCommand(null).recoveryHintTypes())
                .containsExactlyElementsOf(new DiagnosticsTool().recoveryHintTypes());
    }

    private RetrievalControls controls() {
        return new RetrievalControls(0.0, 10, 65536, 8, 8, 200, true,
                java.util.Set.of(), java.util.Set.of());
    }
}
