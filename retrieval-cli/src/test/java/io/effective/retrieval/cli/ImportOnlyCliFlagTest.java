package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.cli.commands.ImpactCommand;
import io.effective.retrieval.core.api.model.GenerationFreshnessState;
import io.effective.retrieval.core.api.model.ImpactQuery;
import io.effective.retrieval.core.api.model.ImpactResult;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 490 (T027): {@code er impact --include-import-only} reaches the same control MCP's
 * {@code includeImportOnly} sets, defaults off, and does not swallow a following positional or flag.
 */
class ImportOnlyCliFlagTest {

    @Test
    void theFlagReachesTheControls() {
        CapturingService service = new CapturingService();

        CliTestFixture.Invocation invocation = CliTestFixture.run(new RetrievalCliFacade(service),
                "impact", "java.class:x", "--include-import-only", "--max-depth", "2");

        assertThat(invocation.exitCode()).as(invocation.stderr()).isZero();
        assertThat(service.lastQuery.controls().includeImportOnly()).isTrue();
        assertThat(service.lastQuery.controls().maxDepth()).isEqualTo(2);
    }

    @Test
    void omittingTheFlagLeavesItOff() {
        CapturingService service = new CapturingService();

        CliTestFixture.run(new RetrievalCliFacade(service), "impact", "java.class:x");

        assertThat(service.lastQuery.controls().includeImportOnly()).isFalse();
    }

    @Test
    void theFlagIsIndependentOfTheCallsFacetWidens() {
        CapturingService service = new CapturingService();

        CliTestFixture.run(new RetrievalCliFacade(service), "impact", "java.class:x", "--include-may");

        assertThat(service.lastQuery.controls().includeMay()).isTrue();
        assertThat(service.lastQuery.controls().includeImportOnly()).isFalse();
    }

    @Test
    void theBackCompatConstructorKeepsTheWidenOff() {
        ImpactCommand command = new ImpactCommand("java.class:x", null, null, 8, 0.0, 20, 32768, false, false,
                false, null);

        assertThat(command.includeImportOnly()).isFalse();
        assertThat(command.toQuery().controls().includeImportOnly()).isFalse();
    }

    private static final class CapturingService extends RetrievalService {
        private ImpactQuery lastQuery;

        @Override
        public ImpactResult impact(ImpactQuery query) {
            lastQuery = query;
            return new ImpactResult("java.class:x", List.of(), GenerationFreshnessState.CURRENT, null, List.of());
        }
    }
}
