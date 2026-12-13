package io.effective.retrieval.cli;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.service.RetrievalRuntimeFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 456 (FR-002, US1; queue row 18): over a project whose only Java file is a default-package
 * {@code Only.java} at the root, both {@code index} and {@code source-search} exited 2 with
 * "path is required" because source-root detection derived the blank root {@code ""}. This runs the shipped
 * runtime, as a user would.
 */
class RootLevelDefaultPackageCliTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @TempDir
    Path projectRoot;

    private static RetrievalCliFacade facade() {
        return RetrievalCliFacade.withRuntimeFactory(RetrievalRuntimeFactory.localDefault());
    }

    @Test
    void indexAndSourceSearchSucceedOverARootLevelDefaultPackageFile() throws Exception {
        Files.writeString(projectRoot.resolve("Only.java"), "public class Only { void needle() {} }\n");
        RetrievalCliFacade facade = facade();

        // Feature 533: this one-file project publishes INVALID (index.coverage_violation), feature 345's verdict,
        // and the index command now exits 3 for a degraded generation. This test is about root-level paths, so it
        // accepts the degraded result explicitly; DegradedExitTest owns the exit rule.
        CliTestFixture.Invocation index = CliTestFixture.run(facade, "index", projectRoot.toString(),
                "--format", "json", "--degraded-ok");
        assertThat(index.stderr()).doesNotContain("path is required");
        assertThat(index.exitCode()).isZero();
        assertThat(MAPPER.readTree(index.stdout().strip()).path("ok").asBoolean()).isTrue();

        CliTestFixture.Invocation search = CliTestFixture.run(facade, "source-search", "needle",
                "--project-root", projectRoot.toString(), "--format", "json");
        assertThat(search.stderr()).doesNotContain("path is required");
        assertThat(search.exitCode()).isZero();
        JsonNode hits = MAPPER.readTree(search.stdout().strip()).path("hits");
        assertThat(hits).hasSize(1);
        assertThat(hits.get(0).path("path").asText()).isEqualTo("Only.java");
        assertThat(hits.get(0).path("line").asInt()).isEqualTo(1);
    }
}
