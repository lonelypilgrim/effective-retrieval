package io.effective.retrieval.tests.contract;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 371, T-041 — an audit against writing a test that CANNOT FAIL.
 *
 * <p>Spec US-2 AS-3 asked for fail-fast on an "unknown group name". Once membership was typed as
 * {@code Map<String, LinkTypeTier>}, an unknown tier became <b>unrepresentable</b>: the compiler rejects
 * it, so a runtime test for that case could never fail. Plan D10 marked it N/A and forbade emitting one.
 *
 * <p>This audit exists because the prohibition is easy to forget and impossible to see in a green build
 * — a constant-true test looks exactly like a passing one. Feature 360 shipped three of them.
 *
 * <p>The runtime failure paths that DO exist are {@code linktype.group.conflict} (two plugins, different
 * tiers) and {@code linktype.group.unowned} (a type the plugin does not own); both are asserted with
 * exact codes in {@code LinkTypeGroupRegistryTest}.
 */
class SemanticGroupVacuousTestAuditTest {

    /**
     * Phrases that would indicate someone wrote the forbidden unknown-tier runtime test. Matched
     * case-insensitively, because the name would plausibly appear as {@code rejectsUnknownTier...} or
     * {@code unknownTier...} depending on position — a case-sensitive list would silently miss half of
     * them, which is the failure mode this whole file is about.
     */
    private static final List<String> FORBIDDEN_MARKERS = List.of(
            "unknowngroupname",
            "unknowntier",
            "invalidtier");

    /** This file names every marker by construction; scanning it would make the audit self-defeating. */
    private static final String SELF = "SemanticGroupVacuousTestAuditTest.java";

    private static Path repoRoot() {
        Path here = Path.of("").toAbsolutePath();
        while (here != null && !Files.exists(here.resolve("retrieval-core-api"))) {
            here = here.getParent();
        }
        return here;
    }

    @Test
    @DisplayName("no test asserts fail-fast on an unknown tier — it is unrepresentable, so it cannot fail")
    void noUnknownTierRuntimeTestExists() throws IOException {
        Path root = repoRoot();
        assertThat(root).isNotNull();

        List<String> offenders = new ArrayList<>();
        for (Path module : List.of(
                root.resolve("retrieval-core-runtime/src/test/java"),
                root.resolve("retrieval-core-api/src/test/java"),
                root.resolve("retrieval-tests/src/test/java"),
                root.resolve("retrieval-cluster-core/src/test/java"))) {
            if (!Files.isDirectory(module)) {
                continue;
            }
            try (Stream<Path> files = Files.walk(module)) {
                for (Path file : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                    if (file.getFileName().toString().equals(SELF)) {
                        continue;
                    }
                    String source = Files.readString(file, StandardCharsets.UTF_8);
                    if (!source.contains("LinkTypeTier")) {
                        continue;
                    }
                    String haystack = source.toLowerCase(java.util.Locale.ROOT);
                    for (String marker : FORBIDDEN_MARKERS) {
                        if (haystack.contains(marker)) {
                            offenders.add(root.relativize(file) + " contains '" + marker + "'");
                        }
                    }
                }
            }
        }

        assertThat(offenders)
                .as("plan D10: with a typed enum an unknown tier cannot be constructed, so a runtime "
                        + "test for it is a constant-true control (TQ-007). The real fail paths are the "
                        + "conflict and unowned-declaration codes, which have exact-string tests.")
                .isEmpty();
    }

    @Test
    @DisplayName("the audit can fail — its markers match a planted example")
    void theAuditItselfCanFail() {
        // The audit is itself a negative control, so it needs its own constancy check: an audit whose
        // markers never match reports a clean tree forever. Twice in this feature a pattern silently
        // matched less than it appeared to.
        String planted = "void rejectsUnknownTierAtRuntime() { /* LinkTypeTier */ }"
                .toLowerCase(java.util.Locale.ROOT);
        assertThat(FORBIDDEN_MARKERS.stream().anyMatch(planted::contains))
                .as("at least one marker must match a plausible offending test name — the first draft "
                        + "of this check compared a capitalised name against lower-case markers and "
                        + "reported a clean tree for the wrong reason")
                .isTrue();
    }
}
