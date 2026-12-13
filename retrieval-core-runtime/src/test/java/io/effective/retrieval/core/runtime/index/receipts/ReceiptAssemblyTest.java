package io.effective.retrieval.core.runtime.index.receipts;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.plugin.sdk.FileSelector;
import io.effective.retrieval.core.api.plugin.skip.SkipCategory;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 533 (T019, T020, T021, research D7, D9, D10): the receipt set's assembly rules, one at a time.
 * `ReceiptsFullRunTest` and `ReceiptsIncrementalTest` cover the same rules through real index runs. This test pins
 * each carry rule apart, so a change to one rule fails here by name.
 */
class ReceiptAssemblyTest {

    private static final String SAFE = "safe";
    private static final String UNSAFE = "unsafe";
    private static final String REUSED = "reused";
    private static final String NO_DOMAIN = "nodomain";

    @TempDir
    Path root;

    private static Diagnostic skip(String code, String path) {
        return new Diagnostic(code, DiagnosticSeverity.WARN, "m", List.of(), path, List.of(), "a", "g", "p",
                Map.of());
    }

    private static List<String> rows(ReceiptSet set) {
        return set.receipts().stream().map(r -> r.pluginId() + "|" + r.path() + "|" + r.code()).toList();
    }

    private static SkipReceipt receipt(String plugin, String path, String code, SkipCategory category) {
        return new SkipReceipt(plugin, path, code, category, Map.of("from", "prior"));
    }

    private static Map<String, FileSelector> domains() {
        Map<String, FileSelector> domains = new TreeMap<>();
        domains.put(SAFE, FileSelector.matching(path -> path.endsWith(".a")));
        domains.put(UNSAFE, FileSelector.matching(path -> path.endsWith(".b")));
        domains.put(REUSED, FileSelector.matching(path -> path.endsWith(".a")));
        return domains;
    }

    private static final List<String> ACTIVE = List.of(SAFE, UNSAFE, REUSED, NO_DOMAIN);

    /**
     * The prior generation: one receipt per plugin on each of three files, and pathless counts for two plugins. One
     * of the reused plugin's two pathless counts came from its link phase.
     */
    private static ReceiptSet prior() {
        TreeMap<String, ReceiptSet.InventoryRow> inventory = new TreeMap<>();
        inventory.put("kept.a", row(Set.of(SAFE), Set.of(SAFE, REUSED)));
        inventory.put("changed.a", row(Set.of(), Set.of(SAFE, REUSED)));
        inventory.put("gone.a", row(Set.of(), Set.of(SAFE, REUSED)));
        inventory.put("other.b", row(Set.of(), Set.of(UNSAFE)));
        return new ReceiptSet(new TreeSet<>(Set.of(NO_DOMAIN)), inventory, List.of(
                receipt(SAFE, "kept.a", "safe.parse_failure", SkipCategory.PARSE_FAILED),
                receipt(SAFE, "changed.a", "safe.parse_failure", SkipCategory.PARSE_FAILED),
                receipt(SAFE, "gone.a", "safe.read_failure", SkipCategory.UNREADABLE),
                receipt(UNSAFE, "other.b", "unsafe.file_too_large", SkipCategory.TOO_LARGE),
                receipt(REUSED, "kept.a", "reused.parse_failure", SkipCategory.PARSE_FAILED),
                receipt(REUSED, "changed.a", "reused.parse_failure", SkipCategory.PARSE_FAILED),
                receipt(REUSED, "added-later.a", "reused.parse_failure", SkipCategory.PARSE_FAILED)),
                Map.of(SAFE, Map.of(SkipCategory.OTHER, 4L), REUSED, Map.of(SkipCategory.PARSE_FAILED, 2L)),
                Map.of(REUSED, Map.of(SkipCategory.PARSE_FAILED, 1L)));
    }

    private static ReceiptSet.InventoryRow row(Set<String> produced, Set<String> matched) {
        return new ReceiptSet.InventoryRow(new TreeSet<>(produced), new TreeSet<>(matched));
    }

    private static ReceiptAssembly.Incremental incremental(Optional<ReceiptSet> prior) {
        return new ReceiptAssembly.Incremental(prior, Set.of("kept.a", "other.b", "added-later.a"),
                Set.of("changed.a", "gone.a"), Set.of(SAFE), Set.of(REUSED));
    }

    @Test
    void aFullRunIsExactlyWhatTheRunRecordedOverTheWalk() {
        ReceiptTap tap = new ReceiptTap(root);
        tap.collector().offer(SAFE, skip("safe.parse_failure", "x.a"));
        tap.collector().offer(UNSAFE, skip("unsafe.read_failure", null));
        tap.produced(SAFE, List.of("y.a", " ", "y.a"));
        tap.produced(UNSAFE, null);

        ReceiptSet set = ReceiptAssembly.assemble(List.of("x.a", "y.a", "z.txt"), domains(), ACTIVE, tap, null)
                .orElseThrow();

        assertThat(rows(set)).containsExactly("safe|x.a|safe.parse_failure");
        assertThat(set.unattributedByPlugin()).isEqualTo(Map.of(UNSAFE, Map.of(SkipCategory.UNREADABLE, 1L)));
        assertThat(set.undeterminedDomainPlugins()).containsExactly(NO_DOMAIN);
        assertThat(set.inventory().keySet()).containsExactly("x.a", "y.a", "z.txt");
        assertThat(set.inventory().get("y.a").producedBy()).containsExactly(SAFE);
        assertThat(set.inventory().get("x.a").producedBy()).isEmpty();
        assertThat(set.inventory().get("x.a").matchedBy()).containsExactly(REUSED, SAFE);
        assertThat(set.inventory().get("z.txt").matchedBy()).as("no resolved domain accepts it").isEmpty();
    }

    @Test
    void aReceiptForAPathTheWalkDidNotKeepStillGetsAnInventoryRowWithItsMatches() {
        ReceiptTap tap = new ReceiptTap(root);
        tap.collector().offer(SAFE, skip("safe.file_too_large", "outside-walk.a"));

        ReceiptSet set = ReceiptAssembly.assemble(List.of(), domains(), ACTIVE, tap, null).orElseThrow();

        assertThat(set.inventory().keySet()).containsExactly("outside-walk.a");
        assertThat(set.inventory().get("outside-walk.a").matchedBy()).containsExactly(REUSED, SAFE);
    }

    @Test
    void anIncrementalRunWithoutAPriorSetPublishesNothingRatherThanAFreshSubset() {
        ReceiptTap tap = new ReceiptTap(root);
        tap.collector().offer(SAFE, skip("safe.parse_failure", "changed.a"));

        assertThat(ReceiptAssembly.assemble(List.of("changed.a"), domains(), ACTIVE, tap,
                incremental(Optional.empty()))).isEmpty();
    }

    @Test
    void aSafePluginCarriesOnlyItsUnchangedFilesAndAFreshReceiptReplacesThePriorOne() {
        ReceiptTap tap = new ReceiptTap(root);
        // changed.a re-extracted cleanly: no fresh receipt. kept.a was not re-extracted.
        ReceiptSet set = ReceiptAssembly.assemble(List.of("kept.a", "changed.a", "other.b"), domains(), ACTIVE, tap,
                incremental(Optional.of(prior()))).orElseThrow();

        assertThat(rows(set)).filteredOn(row -> row.startsWith(SAFE + "|"))
                .as("kept.a carries; the changed file's receipt is gone; the deleted file's is gone")
                .containsExactly("safe|kept.a|safe.parse_failure");
        assertThat(set.inventory().get("kept.a").producedBy()).as("prior production on an unchanged file carries")
                .contains(SAFE);
        assertThat(set.inventory()).doesNotContainKey("gone.a");
    }

    @Test
    void aFreshReceiptWithThePriorKeyIsKeptOnceWithItsFreshDetails() {
        ReceiptTap tap = new ReceiptTap(root);
        tap.collector().offer(SAFE, new Diagnostic("safe.parse_failure", DiagnosticSeverity.WARN, "m", List.of(),
                "kept.a", List.of(), "a", "g", "p", Map.of("from", "fresh")));

        ReceiptSet set = ReceiptAssembly.assemble(List.of("kept.a"), domains(), ACTIVE, tap,
                incremental(Optional.of(prior()))).orElseThrow();

        assertThat(set.receipts()).filteredOn(r -> r.pluginId().equals(SAFE))
                .singleElement().satisfies(r -> assertThat(r.details()).containsEntry("from", "fresh"));
    }

    @Test
    void anUnsafePluginThatReExtractedIsEntirelyFresh() {
        ReceiptTap tap = new ReceiptTap(root);
        ReceiptSet set = ReceiptAssembly.assemble(List.of("other.b"), domains(), ACTIVE, tap,
                incremental(Optional.of(prior()))).orElseThrow();

        assertThat(rows(set)).as("other.b is unchanged, but its plugin is neither safe nor reused")
                .noneMatch(row -> row.startsWith(UNSAFE + "|"));
    }

    @Test
    void aReusedPluginCarriesEveryPathThatIsNotChangedOrDeletedAndItsArtifactPhasePathlessCounts() {
        ReceiptTap tap = new ReceiptTap(root);
        // A reused plugin's extraction did not run; only its link phase can emit this run.
        tap.collector().linkPass(REUSED).accept(skip("reused.parse_failure", null));
        tap.collector().offer(SAFE, skip("safe.parse_failure", null));

        ReceiptSet set = ReceiptAssembly.assemble(List.of("kept.a", "changed.a"), domains(), ACTIVE, tap,
                incremental(Optional.of(prior()))).orElseThrow();

        assertThat(rows(set)).filteredOn(row -> row.startsWith(REUSED + "|")).containsExactly(
                "reused|added-later.a|reused.parse_failure", "reused|kept.a|reused.parse_failure");
        assertThat(set.unattributedByPlugin().get(REUSED))
                .as("the prior artifact-phase 1 (2 minus the link share 1) plus this run's link phase 1, never 3")
                .isEqualTo(Map.of(SkipCategory.PARSE_FAILED, 2L));
        assertThat(set.linkUnattributedByPlugin()).as("the link share is this run's alone")
                .isEqualTo(Map.of(REUSED, Map.of(SkipCategory.PARSE_FAILED, 1L)));
        assertThat(set.unattributedByPlugin().get(SAFE))
                .as("D10 gap: a safe plugin's prior pathless counts are not carried, only this run's")
                .isEqualTo(Map.of(SkipCategory.PARSE_FAILED, 1L));
    }

    /** Feature 533 (final review fold): the prior link share is never carried, even when nothing replaces it. */
    @Test
    void aReusedPluginWhoseLinkPhaseIsSilentThisRunCarriesOnlyItsArtifactPhaseShare() {
        ReceiptTap tap = new ReceiptTap(root);

        ReceiptSet set = ReceiptAssembly.assemble(List.of("kept.a", "changed.a"), domains(), ACTIVE, tap,
                incremental(Optional.of(prior()))).orElseThrow();

        assertThat(set.unattributedByPlugin()).as("2 prior, of which the link phase's 1 is not carried")
                .isEqualTo(Map.of(REUSED, Map.of(SkipCategory.PARSE_FAILED, 1L)));
        assertThat(set.linkUnattributedByPlugin()).isEmpty();
    }

    /** A prior total that is all link share carries nothing: the plugin drops out, and the set is valid. */
    @Test
    void aReusedPluginWhosePriorCountWasAllLinkPhaseCarriesNothingAndDoesNotThrow() {
        Map<String, Map<SkipCategory, Long>> twice = Map.of(REUSED, Map.of(SkipCategory.PARSE_FAILED, 2L));
        ReceiptSet prior = new ReceiptSet(new TreeSet<>(), new TreeMap<>(), List.of(), twice, twice);

        ReceiptSet set = ReceiptAssembly.assemble(List.of("kept.a"), domains(), ACTIVE, new ReceiptTap(root),
                incremental(Optional.of(prior))).orElseThrow();

        assertThat(set.unattributedByPlugin()).isEmpty();
        assertThat(set.linkUnattributedByPlugin()).isEmpty();
    }

    @Test
    void aFullRunRecordsItsLinkPhaseShareBesideTheTotal() {
        ReceiptTap tap = new ReceiptTap(root);
        tap.collector().offer(SAFE, skip("safe.parse_failure", null));
        tap.collector().linkPass(SAFE).accept(skip("safe.parse_failure", null));

        ReceiptSet set = ReceiptAssembly.assemble(List.of("kept.a"), domains(), ACTIVE, tap, null).orElseThrow();

        assertThat(set.unattributedByPlugin()).isEqualTo(Map.of(SAFE, Map.of(SkipCategory.PARSE_FAILED, 2L)));
        assertThat(set.linkUnattributedByPlugin()).isEqualTo(Map.of(SAFE, Map.of(SkipCategory.PARSE_FAILED, 1L)));
    }

    @Test
    void anActivePluginWithoutAResolvedDomainIsUndetermined() {
        ReceiptSet set = ReceiptAssembly.assemble(List.of("a.a"), Map.of(SAFE, FileSelector.acceptAll()),
                List.of(SAFE, UNSAFE), new ReceiptTap(root), null).orElseThrow();

        assertThat(set.undeterminedDomainPlugins()).containsExactly(UNSAFE);
        assertThat(set.inventory().get("a.a").matchedBy()).containsExactly(SAFE);
    }
}
