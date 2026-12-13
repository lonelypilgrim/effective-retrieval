package io.effective.retrieval.cli;

import io.effective.retrieval.core.api.model.SearchPageDefault;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 389 (FR-001, C1 — CLI half at the seam): {@code search} without {@code --max-results}
 * resolves the search-surface constant, observed on the controls the option parser hands to the
 * facade; an explicit flag still overrides. The served-page pin on the wire is
 * {@code SearchPageDefaultServedTest} in {@code tests/contract}.
 */
class SearchPageDefaultCliPinTest {

    @Test
    void searchWithoutMaxResultsResolvesTheSearchPageDefault() {
        CliEntrypointFixture.CapturingFacade facade = CliEntrypointFixture.facade();
        CliTestFixture.Invocation inv = CliTestFixture.run(facade, "search", "order", "--format", "plain");
        assertThat(inv.exitCode()).isZero();
        assertThat(facade.controls.maxResults()).isEqualTo(SearchPageDefault.ROWS);
    }

    @Test
    void anExplicitMaxResultsStillOverridesTheDefault() {
        CliEntrypointFixture.CapturingFacade facade = CliEntrypointFixture.facade();
        CliTestFixture.run(facade, "search", "order", "--max-results", "7", "--format", "plain");
        assertThat(facade.controls.maxResults()).isEqualTo(7);
    }

    @Test
    void theSearchUsageNamesTheDefault() {
        CliTestFixture.Invocation inv = CliTestFixture.run(CliEntrypointFixture.facade(), "search");
        assertThat(inv.stderr()).contains("default " + SearchPageDefault.ROWS);
    }
}
