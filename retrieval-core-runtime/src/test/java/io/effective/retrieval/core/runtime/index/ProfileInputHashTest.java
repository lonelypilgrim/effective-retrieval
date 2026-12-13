package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.ManualLinkSpec;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 157 (T004): the from-scratch profile-input hash. T-1 sensitivity matrix — a change to EACH
 * input independently flips the hash (so a profile/plugin change fires the full-rebuild fallback even
 * with NO file change, FR-009/FR-017). T-2 determinism — the same inputs in different Map iteration
 * order yield the SAME hash (FR-017). Exact-string assertions.
 */
class ProfileInputHashTest {

    private static final List<String> EXCLUDES = List.of("**/generated/**");
    private static final List<String> PLUGINS = List.of("java-source", "tests-junit");
    private static final String SCHEMA = "1";
    /**
     * Feature 351: the resolved tokenization mode, a fingerprint input beside the schema version.
     * Held fixed here so every existing cell keeps isolating the input it was written to isolate;
     * the mode's own effect is covered by {@code TokenizationModeRebuildTriggerTest}.
     */
    private static final String MODE = "legacy";

    private ProjectProfile profile(List<String> includes, List<String> excludesUnusedInProfile,
            Map<String, Object> pluginSettings, List<ManualLinkSpec> manualLinks,
            Map<String, List<String>> sourceRoots) {
        return new ProjectProfile("default", Path.of("/proj"), includes, excludesUnusedInProfile,
                pluginSettings, manualLinks, sourceRoots, "gen-1");
    }

    private ProjectProfile baseline() {
        Map<String, Object> settings = new LinkedHashMap<>();
        settings.put("java-source", Map.of("weight", 3));
        Map<String, List<String>> roots = new LinkedHashMap<>();
        roots.put("java-source", List.of("src/main/java"));
        return profile(List.of("src/**"), List.of(), settings,
                List.of(new ManualLinkSpec("a:x", "b:y", "manual.relates_to", "because")), roots);
    }

    private String hashOf(ProjectProfile profile) {
        return ProfileInputHash.compute(profile, EXCLUDES, PLUGINS, SCHEMA, MODE);
    }

    /**
     * Feature 490 (T009): the hash of {@link #baseline()} as computed by the merge-base build
     * (274a804a8), before {@code ProfileInputHash} learned plugin fingerprints. A plugin that returns no
     * fingerprint must leave every existing index's hash exactly where it was, or every index would
     * full-rebuild on upgrade.
     */
    private static final String MERGE_BASE_BASELINE_HASH =
            "sha256:cc5468ed70565cc3fc98dc3478b36ed66a0b2edd1e6e0de1c8ff71ef5ee67ba8";

    @Test
    void baselineHashEqualsTheMergeBaseLiteral() {
        assertThat(hashOf(baseline())).isEqualTo(MERGE_BASE_BASELINE_HASH);
    }

    @Test
    void emptyPluginFingerprintsLeaveTheMergeBaseHash() {
        Map<String, String> empty = new LinkedHashMap<>();
        empty.put("java-source", "");
        empty.put("tests-junit", "");
        assertThat(ProfileInputHash.compute(baseline(), EXCLUDES, PLUGINS, SCHEMA, MODE, empty))
                .isEqualTo(MERGE_BASE_BASELINE_HASH);
        assertThat(ProfileInputHash.compute(baseline(), EXCLUDES, PLUGINS, SCHEMA, MODE, Map.of()))
                .isEqualTo(MERGE_BASE_BASELINE_HASH);
    }

    @Test
    void nonEmptyPluginFingerprintFlipsTheHash() {
        String on = ProfileInputHash.compute(baseline(), EXCLUDES, PLUGINS, SCHEMA, MODE,
                Map.of("java-source", "referencesType=on"));
        assertThat(on).isNotEqualTo(MERGE_BASE_BASELINE_HASH);
        assertThat(ProfileInputHash.compute(baseline(), EXCLUDES, PLUGINS, SCHEMA, MODE,
                Map.of("java-source", "referencesType=off"))).isNotEqualTo(on);
        // The fingerprint is attributed to its plugin: the same string under another id is another input.
        assertThat(ProfileInputHash.compute(baseline(), EXCLUDES, PLUGINS, SCHEMA, MODE,
                Map.of("tests-junit", "referencesType=on"))).isNotEqualTo(on);
    }

    @Test
    void pluginFingerprintsAreOrderedByPluginId() {
        Map<String, String> forward = new LinkedHashMap<>();
        forward.put("java-source", "a=1");
        forward.put("tests-junit", "b=2");
        Map<String, String> reversed = new LinkedHashMap<>();
        reversed.put("tests-junit", "b=2");
        reversed.put("java-source", "a=1");
        assertThat(ProfileInputHash.compute(baseline(), EXCLUDES, PLUGINS, SCHEMA, MODE, forward))
                .isEqualTo(ProfileInputHash.compute(baseline(), EXCLUDES, PLUGINS, SCHEMA, MODE, reversed));
    }

    @Test
    void hashIsSha256Prefixed() {
        String hash = hashOf(baseline());
        assertThat(hash).startsWith("sha256:");
        assertThat(hash).hasSize("sha256:".length() + 64); // 32 bytes hex
    }

    @Test
    void includeChangeFlipsHash() {
        String before = hashOf(baseline());
        ProjectProfile changed = profile(List.of("src/**", "lib/**"),
                List.of(), baseline().pluginSettings(), baseline().manualLinks(), baseline().sourceRoots());
        assertThat(hashOf(changed)).isNotEqualTo(before);
    }

    @Test
    void excludeChangeFlipsHash() {
        String before = hashOf(baseline());
        String after = ProfileInputHash.compute(baseline(), List.of("**/build/**"), PLUGINS, SCHEMA, MODE);
        assertThat(after).isNotEqualTo(before);
    }

    /**
     * Feature 355 relies on this being true and nothing local to that feature says so.
     * {@code IndexingCoordinator.reloadsEveryCachedArtifact} treats a producer that is not an ACTIVE
     * plugin id as ignorable. That would be wrong for a producer belonging to a plugin that was active
     * when the cache was written and is not active now — its cached artifacts would reload though a
     * full rebuild would not mint them. The state is unreachable only because the roster is a section
     * of this hash, so a roster change plans the run as a FULL REBUILD, which never consults the
     * reload rule at all. If this case ever goes red, that predicate becomes unsound.
     */
    @Test
    void activePluginRosterChangeFlipsHash() {
        String before = hashOf(baseline());
        String removed = ProfileInputHash.compute(baseline(), List.of(),
                PLUGINS.subList(0, PLUGINS.size() - 1), SCHEMA, MODE);
        String added = ProfileInputHash.compute(baseline(), List.of(),
                java.util.stream.Stream.concat(PLUGINS.stream(), java.util.stream.Stream.of("new-plugin"))
                        .toList(), SCHEMA, MODE);
        assertThat(removed).isNotEqualTo(before);
        assertThat(added).isNotEqualTo(before);
    }

    @Test
    void singlePluginSettingsValueChangeFlipsHash() {
        String before = hashOf(baseline());
        Map<String, Object> settings = new LinkedHashMap<>();
        settings.put("java-source", Map.of("weight", 5)); // 3 -> 5
        ProjectProfile changed = profile(baseline().includePatterns(), List.of(), settings,
                baseline().manualLinks(), baseline().sourceRoots());
        assertThat(hashOf(changed)).isNotEqualTo(before);
    }

    @Test
    void sourceRootChangeFlipsHash() {
        String before = hashOf(baseline());
        Map<String, List<String>> roots = new LinkedHashMap<>();
        roots.put("java-source", List.of("src/main/java", "src/gen/java"));
        ProjectProfile changed = profile(baseline().includePatterns(), List.of(),
                baseline().pluginSettings(), baseline().manualLinks(), roots);
        assertThat(hashOf(changed)).isNotEqualTo(before);
    }

    @Test
    void manualLinkChangeFlipsHash() {
        String before = hashOf(baseline());
        ProjectProfile changed = profile(baseline().includePatterns(), List.of(),
                baseline().pluginSettings(),
                List.of(new ManualLinkSpec("a:x", "b:y", "manual.relates_to", "DIFFERENT rationale")),
                baseline().sourceRoots());
        assertThat(hashOf(changed)).isNotEqualTo(before);
    }

    @Test
    void pluginSetChangeFlipsHash() {
        String before = hashOf(baseline());
        String after = ProfileInputHash.compute(baseline(), EXCLUDES,
                List.of("java-source"), SCHEMA, MODE); // dropped tests-junit
        assertThat(after).isNotEqualTo(before);
    }

    @Test
    void schemaVersionChangeFlipsHash() {
        String before = hashOf(baseline());
        String after = ProfileInputHash.compute(baseline(), EXCLUDES, PLUGINS, "2", MODE);
        assertThat(after).isNotEqualTo(before);
    }

    @Test
    void determinismUnderDifferentMapOrder() {
        Map<String, Object> settingsA = new LinkedHashMap<>();
        settingsA.put("java-source", Map.of("weight", 3, "alpha", 1));
        settingsA.put("tests-junit", Map.of("scope", "test"));
        Map<String, List<String>> rootsA = new LinkedHashMap<>();
        rootsA.put("java-source", List.of("src/main/java"));
        rootsA.put("tests-junit", List.of("src/test/java"));
        ProjectProfile a = profile(List.of("src/**"), List.of(), settingsA, baseline().manualLinks(), rootsA);

        // Same content, DIFFERENT insertion order in every Map (incl. the nested pluginSettings map).
        Map<String, Object> settingsB = new LinkedHashMap<>();
        settingsB.put("tests-junit", Map.of("scope", "test"));
        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("alpha", 1);
        nested.put("weight", 3);
        settingsB.put("java-source", nested);
        Map<String, List<String>> rootsB = new LinkedHashMap<>();
        rootsB.put("tests-junit", List.of("src/test/java"));
        rootsB.put("java-source", List.of("src/main/java"));
        ProjectProfile b = profile(List.of("src/**"), List.of(), settingsB, baseline().manualLinks(), rootsB);

        assertThat(hashOf(a)).isEqualTo(hashOf(b));
    }

    @Test
    void pluginIdOrderDoesNotAffectHash() {
        String forward = ProfileInputHash.compute(baseline(), EXCLUDES,
                List.of("java-source", "tests-junit"), SCHEMA, MODE);
        String reversed = ProfileInputHash.compute(baseline(), EXCLUDES,
                List.of("tests-junit", "java-source"), SCHEMA, MODE);
        assertThat(forward).isEqualTo(reversed);
    }
}
