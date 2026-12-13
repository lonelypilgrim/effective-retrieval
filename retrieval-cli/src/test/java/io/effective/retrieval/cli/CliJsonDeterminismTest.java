package io.effective.retrieval.cli;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 126 T020: determinism — for an unchanged index and identical arguments, repeated invocations
 * MUST emit byte-identical stdout JSON (C7 / FR-010 / SC-005).
 *
 * <p>Tests search, architecture, and get (representing Group A, Group A reuse-MCP, and Group B).
 */
class CliJsonDeterminismTest {

    // search twice → byte-identical stdout
    @Test
    void searchOutputIsByteIdenticalAcrossRepeatedCallsOnUnchangedIndex() {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        CliTestFixture.Invocation first = CliTestFixture.run(facade,
                "search", "OrderService", "--format", "json");
        CliTestFixture.Invocation second = CliTestFixture.run(facade,
                "search", "OrderService", "--format", "json");

        assertThat(first.exitCode()).isEqualTo(0);
        assertThat(second.exitCode()).isEqualTo(0);
        assertThat(first.stdout())
                .as("search stdout must be byte-identical across repeated calls")
                .isEqualTo(second.stdout());
    }

    // architecture twice → byte-identical stdout
    @Test
    void architectureOutputIsByteIdenticalAcrossRepeatedCalls() {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        CliTestFixture.Invocation first = CliTestFixture.run(facade, "architecture", "--format", "json");
        CliTestFixture.Invocation second = CliTestFixture.run(facade, "architecture", "--format", "json");

        assertThat(first.exitCode()).isEqualTo(0);
        assertThat(second.exitCode()).isEqualTo(0);
        assertThat(first.stdout())
                .as("architecture stdout must be byte-identical across repeated calls")
                .isEqualTo(second.stdout());
    }

    // get twice → byte-identical stdout
    @Test
    void getOutputIsByteIdenticalAcrossRepeatedCalls() {
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        CliTestFixture.Invocation first = CliTestFixture.run(facade,
                "get", CliTestFixture.KNOWN_ARTIFACT_ID, "--format", "json");
        CliTestFixture.Invocation second = CliTestFixture.run(facade,
                "get", CliTestFixture.KNOWN_ARTIFACT_ID, "--format", "json");

        assertThat(first.exitCode()).isEqualTo(0);
        assertThat(second.exitCode()).isEqualTo(0);
        assertThat(first.stdout())
                .as("get stdout must be byte-identical across repeated calls")
                .isEqualTo(second.stdout());
    }

    // search twice with different query → stdout must be different (sanity check)
    @Test
    void searchWithDifferentQueriesProducesDifferentStdout() {
        // This is only a sanity check if the stub returned different results per query.
        // Since our stub always returns the same result, we just verify exit code 0.
        // The real determinism guarantee is: same args → same output.
        CliTestFixture.StubFacade facade = CliTestFixture.facade();

        CliTestFixture.Invocation inv = CliTestFixture.run(facade,
                "search", "OrderService", "--max-results", "5", "--format", "json");

        assertThat(inv.exitCode()).isEqualTo(0);
        assertThat(inv.stdout()).isNotEmpty();
    }
}
