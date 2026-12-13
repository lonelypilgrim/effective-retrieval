package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.QueryGuardBounds;
import io.effective.retrieval.core.runtime.service.RetrievalService;
import org.junit.jupiter.api.Test;

/**
 * Feature 392 (T024, FR-010, SC-008, contract C4): the CLI's search usage line states the ceiling
 * AND its unit from the one constant, so the documented number and the served bound cannot drift.
 * Omitting the required query argument prints the usage line on stderr (the existing precedent).
 */
class SearchUsageCeilingTest {

    @Test
    void theSearchUsageLineStatesTheCeilingInCodePointsAndTheCode() {
        CliTestFixture.Invocation inv = CliTestFixture.run(new RetrievalCliFacade(new RetrievalService()), "search");

        assertThat(inv.stderr())
                .contains("at most " + QueryGuardBounds.CEILING + " Unicode code points")
                .contains("search.query_ceiling_exceeded");
    }
}
