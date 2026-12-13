package io.effective.retrieval.core.runtime.index;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 351 (FR-015a, T050): a change to the RESOLVED tokenization mode must move the persisted
 * indexing-input fingerprint, so the next index run takes the full-rebuild branch.
 *
 * <p><b>Why the resolved value and not the profile key.</b> {@code pluginSettings} is already hashed,
 * so an EDITED key moves the fingerprint for free. That covers only half the cases. When FR-032 flips
 * the built-in default, a project with no {@code tokenization} key has byte-identical YAML: a
 * key-only hash would not move, {@code IncrementalIndexingPlan} would take the incremental branch, and
 * an incremental run would be free to write terms from one analysis chain into an index stamped for
 * the other — two vocabularies inside a single generation, which is the defect this feature exists to
 * remove.
 *
 * <p>That case is the one the first two tests below cover, with the key ABSENT. The third covers the
 * edited-key case, so the free half is not left unasserted just because it was free.
 */
class TokenizationModeRebuildTriggerTest {

    private static ProjectProfile profile(Map<String, Object> pluginSettings) {
        return new ProjectProfile("test", Path.of("."), List.of("**/*.java"), List.of(),
                pluginSettings, List.of(), Map.of(), null);
    }

    private static ProjectProfile withoutTokenizationKey() {
        return profile(Map.of("search", Map.of("testDerankingFactor", 0.7)));
    }

    private static ProjectProfile withTokenization(String value) {
        Map<String, Object> search = new HashMap<>();
        search.put("testDerankingFactor", 0.7);
        search.put("tokenization", value);
        return profile(Map.of("search", search));
    }

    private static String hash(ProjectProfile profile, String resolvedMode) {
        return ProfileInputHash.compute(profile, List.of("**/target/**"), List.of("java-source"),
                "6", resolvedMode);
    }

    /**
     * The hole. Same profile — no {@code tokenization} key, byte-identical YAML — but a different
     * RESOLVED default. The fingerprint must still move.
     */
    @Test
    void aChangedResolvedDefaultMovesTheFingerprintEvenWithTheProfileKeyAbsent() {
        ProjectProfile unchangedProfile = withoutTokenizationKey();

        assertThat(hash(unchangedProfile, "identifier-aware"))
                .as("a default flip must move the fingerprint, or no full rebuild fires and an "
                        + "incremental run mixes two term vocabularies in one generation")
                .isNotEqualTo(hash(unchangedProfile, "legacy"));
    }

    /**
     * The control for the test above: with the resolved mode held fixed, the same profile hashes
     * identically. Without this, "the hash moved" could mean the function is simply unstable.
     */
    @Test
    void anUnchangedProfileAndAnUnchangedResolvedModeHashIdentically() {
        assertThat(hash(withoutTokenizationKey(), "legacy"))
                .isEqualTo(hash(withoutTokenizationKey(), "legacy"));
        assertThat(hash(withTokenization("identifier-aware"), "identifier-aware"))
                .isEqualTo(hash(withTokenization("identifier-aware"), "identifier-aware"));
    }

    /** The half that was already covered by {@code pluginSettings}, asserted rather than assumed. */
    @Test
    void anEditedProfileKeyAlsoMovesTheFingerprint() {
        assertThat(hash(withTokenization("identifier-aware"), "identifier-aware"))
                .isNotEqualTo(hash(withTokenization("legacy"), "legacy"));
    }

    /**
     * The mode is a distinct field rather than a value concatenated into a neighbouring one: moving
     * only the mode, with the schema version held fixed, must move the hash, and vice versa. A
     * separator collision would let one input's change cancel another's.
     */
    @Test
    void theModeAndTheSchemaVersionAreIndependentFingerprintInputs() {
        ProjectProfile p = withoutTokenizationKey();

        assertThat(ProfileInputHash.compute(p, List.of(), List.of(), "6", "legacy"))
                .isNotEqualTo(ProfileInputHash.compute(p, List.of(), List.of(), "6", "identifier-aware"));
        assertThat(ProfileInputHash.compute(p, List.of(), List.of(), "6", "legacy"))
                .isNotEqualTo(ProfileInputHash.compute(p, List.of(), List.of(), "7", "legacy"));
        // And the two cannot cancel: "6"+identifier-aware is not "7"+legacy.
        assertThat(ProfileInputHash.compute(p, List.of(), List.of(), "6", "identifier-aware"))
                .isNotEqualTo(ProfileInputHash.compute(p, List.of(), List.of(), "7", "legacy"));
    }

    /**
     * {@code IncrementalIndexingPlan} turns a moved fingerprint into the EXACT reason string this
     * feature reuses. Asserted here so FR-012's "no third rebuild reason is minted" is a pinned fact
     * rather than a design note — a future edit that introduced one would fail this.
     */
    @Test
    void aMovedFingerprintYieldsTheExistingProfileInputChangedReason() {
        List<String> plugins = List.of("java-source");
        String cachedHash = hash(withoutTokenizationKey(), "legacy");
        String currentHash = hash(withoutTokenizationKey(), "identifier-aware");

        FileFactCache.CacheContents cache = new FileFactCache.CacheContents(
                new FileFactCache.CacheHeader(
                        FileFactCache.CACHE_SCHEMA_VERSION, "6", plugins, cachedHash),
                Map.of(), Map.of(), List.of());

        // force = false: the whole claim is that a default flip self-heals with no operator step.
        IncrementalIndexingPlan plan = IncrementalIndexingPlan.decide(
                java.util.Optional.of(cache), currentHash, plugins, "6",
                new ChangeDetector.ChangeSet(Set.of(), Set.of(), Set.of(), Set.of()),
                true, true, true);

        assertThat(plan.decision()).isEqualTo(IncrementalIndexingPlan.Decision.FULL_REBUILD);
        assertThat(plan.fallbackReason())
                .as("FR-012 reuses the EXISTING reason; minting a third would split one condition "
                        + "across two vocabularies for no gain")
                .isEqualTo("profile_input_changed");
    }

    /**
     * The control for the cell above: with the fingerprint UNMOVED and no file change, the same inputs
     * do NOT take the full-rebuild branch. Without it, "a moved hash causes a rebuild" could not be
     * distinguished from "these inputs always cause a rebuild".
     */
    @Test
    void anUnmovedFingerprintDoesNotTakeTheFullRebuildBranch() {
        List<String> plugins = List.of("java-source");
        String stable = hash(withoutTokenizationKey(), "legacy");

        FileFactCache.CacheContents cache = new FileFactCache.CacheContents(
                new FileFactCache.CacheHeader(
                        FileFactCache.CACHE_SCHEMA_VERSION, "6", plugins, stable),
                Map.of(), Map.of(), List.of());

        IncrementalIndexingPlan plan = IncrementalIndexingPlan.decide(
                java.util.Optional.of(cache), stable, plugins, "6",
                new ChangeDetector.ChangeSet(Set.of(), Set.of(), Set.of(), Set.of()),
                true, true, true);

        assertThat(plan.decision()).isNotEqualTo(IncrementalIndexingPlan.Decision.FULL_REBUILD);
    }
}
