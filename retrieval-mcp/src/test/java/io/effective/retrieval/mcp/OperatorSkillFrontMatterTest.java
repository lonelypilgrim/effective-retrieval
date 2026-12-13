package io.effective.retrieval.mcp;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Feature 316 (FR-015 / SC-006): the shipped operator skill. Row #93 requires a versioned skill;
 * a build-time pin binding its version to {@code serverInfo.version} was explicitly clarified OUT
 * of scope, so this asserts the version exists and is non-empty, not that it matches a release.
 */
class OperatorSkillFrontMatterTest {

    private static Path skillFile() {
        // The module runs with retrieval-mcp as CWD; the skill ships at repo root.
        Path fromModule = Path.of("..", "skills", "effective-retrieval", "SKILL.md").normalize();
        return Files.exists(fromModule)
                ? fromModule
                : Path.of("skills", "effective-retrieval", "SKILL.md");
    }

    private static String content() throws IOException {
        return Files.readString(skillFile(), StandardCharsets.UTF_8);
    }

    @Test
    void the_skill_ships_and_declares_a_non_empty_version() throws IOException {
        assertThat(Files.exists(skillFile())).as("operator skill must ship with the feature").isTrue();

        List<String> lines = content().lines().toList();
        assertThat(lines.get(0)).isEqualTo("---");
        String version = lines.stream()
                .filter(line -> line.startsWith("version:"))
                .map(line -> line.substring("version:".length()).trim())
                .findFirst()
                .orElse("");
        assertThat(version).as("front matter must declare a version").isNotEmpty();
    }

    @Test
    void the_skill_teaches_the_same_loop_the_instructions_do() throws IOException {
        // The skill and initialize.instructions are aligned by hand, not generated, so drift
        // between them is exactly the risk worth a test.
        String skill = content();
        assertThat(skill)
                .contains("search_artifacts")
                .contains("get_code_fragment")
                .contains("cite");
    }

    @Test
    void the_skill_carries_the_not_ready_contract_and_a_core_reachable_remediation() throws IOException {
        String skill = content();
        assertThat(skill).contains(AgentInstructions.NOT_READY);
        assertThat(skill).contains(AgentInstructions.REMEDIATION);
        assertThat(skill).contains(AgentInstructions.REMEDIATION_FORCE);
        // FR-007: a Core-tier agent cannot call manage_project_index, so the skill must say so
        // rather than presenting the Advanced tool as the remedy.
        assertThat(skill).contains("Advanced-tier");
    }

    @Test
    void the_skill_tells_agents_to_poll_rather_than_start_a_second_index_run() throws IOException {
        // Mirrors the class-3 rule: an index job already running is its own remedy. Whitespace is
        // normalised because the assertion is about the sentence, not about where markdown wraps it.
        String normalised = content().replaceAll("\\s+", " ");
        assertThat(normalised).contains("poll `" + AgentInstructions.POLL + "`");
        assertThat(normalised).contains("Do not start a second run.");
    }

    @Test
    void the_skill_never_shows_an_invocation_form_the_server_would_reject() throws IOException {
        // `routing` is per-tool: get_tool_docs rejects it without a toolName. The skill and the
        // rendered instructions are aligned BY HAND and have now drifted twice on exactly this
        // sentence — once naming a retired tool, once keeping the bare form after the Java text was
        // fixed. Guard the form, not just the tool name.
        String normalised = content().replaceAll("\\s+", " ");
        int bare = normalised.split("section=routing", -1).length - 1;
        int qualified = normalised.split("section=routing toolName=", -1).length - 1;
        assertThat(qualified)
                .as("every `section=routing` mention must carry a toolName; found %d bare of %d total",
                        bare - qualified, bare)
                .isEqualTo(bare);
    }

    @Test
    void the_skill_never_names_the_retired_index_status_tool() throws IOException {
        // Feature 176 merged index_status into manage_project_index. Naming a tool that no longer
        // resolves is worse than naming none — by FR-007's own rule, guidance an agent cannot
        // execute is indistinguishable from no guidance. Asserted here AND in AgentInstructionsTest
        // because the two texts are aligned by hand and drifted together once already.
        assertThat(content()).doesNotContain("index_status");
    }
}
