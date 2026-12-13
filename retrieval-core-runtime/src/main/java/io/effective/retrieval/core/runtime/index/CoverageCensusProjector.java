package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.plugin.sdk.FileSelector;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 345 — projects the coverage census from the walk the index run ALREADY performs.
 *
 * <p>Pure and deterministic: it takes the accepted path set, the reject tally, the persisted plugin
 * statuses and the resolved type domains, and returns a {@link CoverageCensus}. No {@code Files.walk},
 * no I/O, no run state. Three consequences of that are load-bearing rather than incidental:
 *
 * <ol>
 *   <li><strong>No second traversal.</strong> The census rides {@code walkIndexedFiles}' existing walk.
 *       {@code ChangeDetector.detect}'s separate walk on the incremental path is deliberately NOT
 *       merged — that would touch incremental routing, which this feature has no business changing.</li>
 *   <li><strong>Project-root scope, not source-root scope</strong> (FR-007). The walk's filter is the
 *       profile-level selector; per-plugin root scoping is applied later. A census scoped to resolved
 *       source roots would report "0 of 0" on the very failure this feature exists to expose — the
 *       generation whose extractor was pointed somewhere the files are not.</li>
 *   <li><strong>Rejects are invisible in the walk's result</strong> (FR-005). A file dropped by the
 *       secret skip or the profile selector never enters the returned set, so the excluded-by-rule
 *       count must be tallied ON the walk and is an input here, not something this class can derive.</li>
 * </ol>
 *
 * <p>Type-domain matching is a file-NAME glob over the project-root walk and is deliberately NOT the
 * extractor's effective read scope — core cannot observe that. This is exactly why a non-zero match
 * with zero output is an OBSERVATION (FR-009) rather than a verdict.
 *
 * @since 345
 */
public final class CoverageCensusProjector {

    /**
     * The tool's own workspace, project-relative. Feature 345 (T050): paths under it are the INDEX's
     * output, never project content, and they are removed from the census — from the denominator, from
     * the unclaimed count and from the per-extension breakdown alike.
     *
     * <p>This is not tidiness. The workspace exists on disk by the time the walk runs (the Lucene commit
     * and the graph-snapshot save both precede {@code writeFactCache}), and a project that declares ANY
     * {@code include}/{@code exclude} disables the default generated-dir excludes — so on every such
     * project the selector ACCEPTS {@code .effective-retrieval/lucene/artifacts/_0.cfs} and friends.
     * Counting them would make the census report ER's own Lucene segment files as walked project files
     * that no extractor covered, and would move the published numbers with whatever segment layout
     * Lucene happens to produce.
     */
    public static final String OWN_WORKSPACE_PREFIX = ".effective-retrieval/";

    /** The bucket name for a file with no extension, so the breakdown stays a partition of the walk. */
    public static final String NO_EXTENSION = "<none>";

    private CoverageCensusProjector() {
    }

    /** True when {@code relativePath} names a file inside the tool's own workspace. */
    public static boolean isOwnWorkspacePath(String relativePath) {
        return relativePath != null && relativePath.startsWith(OWN_WORKSPACE_PREFIX);
    }

    /**
     * What the run's project-root walk saw.
     *
     * @param acceptedPaths project-relative paths the walk kept, in walk order (the order the persisted
     *                      path samples inherit, so a later walk cannot reorder them)
     * @param excludedByRuleCount secret-skip plus profile-selector rejects, counted ON the walk
     * @param partialWalk the walk hit an {@code IOException}. Without this flag a truncated inventory is
     *                    indistinguishable from a small project, and every count below silently
     *                    understates
     */
    public record WalkInventory(Set<String> acceptedPaths, int excludedByRuleCount, boolean partialWalk) {
        public WalkInventory {
            acceptedPaths = new LinkedHashSet<>(acceptedPaths == null ? Set.of() : acceptedPaths);
            if (excludedByRuleCount < 0) {
                throw new IllegalArgumentException("excludedByRuleCount must be >= 0");
            }
        }
    }

    /**
     * Projects the census for one generation.
     *
     * @param generationId the generation this census binds to
     * @param inventory what the walk saw
     * @param pluginStatuses the run's per-plugin statuses — the ACTIVE extractor set (FR-036). A plugin
     *                       that was loaded but never ran, or whose source root did not resolve, has a
     *                       status here with {@code artifactCount == 0} and IS active
     * @param resolvedTypeDomains each active plugin's resolved type domain. An ABSENT key means the
     *                            plugin declares no usable file patterns, so its domain is
     *                            undeterminable (FR-013) — rendered as neither clean nor violated
     * @param artifactSourcePaths the source file each produced artifact was extracted from. Some of
     *                            these name library-resolved logical files with no on-disk path, which
     *                            is why the numerator is INTERSECTED with the denominator set rather
     *                            than counted directly (R4)
     * @param generationArtifactCount the generation's total artifact count, needed for FR-016's
     *                                honest-zero conjunct
     */
    public static CoverageCensus project(
            String generationId,
            WalkInventory inventory,
            List<PluginStatus> pluginStatuses,
            Map<String, FileSelector> resolvedTypeDomains,
            Collection<String> artifactSourcePaths,
            int generationArtifactCount) {
        Set<String> accepted = new LinkedHashSet<>(inventory.acceptedPaths());
        accepted.removeIf(CoverageCensusProjector::isOwnWorkspacePath);
        Map<String, FileSelector> domains =
                resolvedTypeDomains == null ? Map.of() : resolvedTypeDomains;
        List<PluginStatus> statuses = pluginStatuses == null ? List.of() : pluginStatuses;

        // One pass over the walk per active domain, accumulating both the per-plugin match list (the
        // bounded sample rides it) and the union that forms the denominator.
        Map<String, List<String>> matchedPathsByPlugin = new LinkedHashMap<>();
        Set<String> claimed = new LinkedHashSet<>();
        for (PluginStatus status : statuses) {
            FileSelector domain = domains.get(status.pluginId());
            if (domain == null) {
                continue;
            }
            List<String> matches = new ArrayList<>();
            for (String path : accepted) {
                if (domain.accepts(path)) {
                    matches.add(path);
                    claimed.add(path);
                }
            }
            matchedPathsByPlugin.put(status.pluginId(), matches);
        }

        int denominator = claimed.size();
        int unclaimed = accepted.size() - denominator;
        // R4: the intersection is the invariant, not an accident. fileOf(artifact) can return an
        // evidence source path for a library-resolved logical name with no on-disk file, so without it
        // the numerator can exceed the denominator.
        Set<String> contributing = new LinkedHashSet<>();
        int outsideWalk = 0;
        for (String path : artifactSourcePaths == null ? List.<String>of() : artifactSourcePaths) {
            if (path == null || path.isBlank()) {
                continue;
            }
            if (claimed.contains(path)) {
                contributing.add(path);
            } else if (!accepted.contains(path)) {
                outsideWalk++;
            }
        }

        List<CoverageCensus.ExtractorRow> rows = new ArrayList<>(statuses.size());
        Map<String, List<String>> samples = new LinkedHashMap<>();
        List<String> domainUnknown = new ArrayList<>();
        for (PluginStatus status : sortedById(statuses)) {
            List<String> matches = matchedPathsByPlugin.get(status.pluginId());
            if (matches == null) {
                domainUnknown.add(status.pluginId());
                rows.add(new CoverageCensus.ExtractorRow(status.pluginId(), null, status.artifactCount(),
                        status.runStatus(), CoverageCensus.DOMAIN_UNKNOWN));
                continue;
            }
            rows.add(new CoverageCensus.ExtractorRow(status.pluginId(), matches.size(),
                    status.artifactCount(), status.runStatus(),
                    matches.isEmpty() ? CoverageCensus.DOMAIN_MATCHED_ZERO
                            : CoverageCensus.DOMAIN_MATCHED_NONZERO));
            if (!matches.isEmpty()) {
                // Persisted rather than re-derived (FR-017): a sample recomputed at read time could vary
                // with a later walk order, and two reads of one generation must agree.
                samples.put(status.pluginId(),
                        List.copyOf(matches.subList(0, Math.min(matches.size(),
                                CoverageCensus.PATH_SAMPLE_LIMIT))));
            }
        }

        List<CoverageCensus.ExtensionCount> allExtensions = extensionCounts(accepted);
        boolean honestZero = generationArtifactCount == 0 && denominator == 0;
        return new CoverageCensus(generationId, bound(allExtensions), bound(rows),
                List.copyOf(domainUnknown),
                inventory.excludedByRuleCount(), unclaimed, outsideWalk,
                contributing.size(), denominator,
                io.effective.retrieval.core.api.model.Completeness.BASIS_LABEL, honestZero,
                inventory.partialWalk(),
                truncation(allExtensions.size(), "extension count cap"),
                truncation(rows.size(), "extractor row cap"),
                Map.copyOf(samples));
    }

    /**
     * FR-001's per-extension walked counts, over the accepted walk.
     *
     * <p>A PARTITION of the accepted set, which is what makes the FR-004 {@code other} remainder
     * derivable rather than a second thing to persist: every accepted path lands in exactly one bucket,
     * so the bucket totals sum to {@code walkedFileCount} and the dropped tail is the difference.
     *
     * <p>Order is fixed here, at index time (FR-017 / SC-007): descending count, then extension name, so
     * two reads of one generation return identical ELEMENT ORDER and the cap keeps the rows a reader is
     * most likely to want.
     */
    private static List<CoverageCensus.ExtensionCount> extensionCounts(Collection<String> accepted) {
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (String path : accepted) {
            counts.merge(extensionOf(path), 1, Integer::sum);
        }
        return counts.entrySet().stream()
                .map(entry -> new CoverageCensus.ExtensionCount(entry.getKey(), entry.getValue()))
                .sorted(java.util.Comparator
                        .comparingInt(CoverageCensus.ExtensionCount::walkedFileCount).reversed()
                        .thenComparing(CoverageCensus.ExtensionCount::extension))
                .toList();
    }

    /**
     * The extension of a project-relative path, INCLUDING the dot, taken from the file NAME.
     *
     * <p>Two shapes are deliberately not extensions: a dot in a directory segment
     * ({@code src/v1.2/Main}) and a leading-dot file name ({@code .gitignore}), which is a whole name
     * rather than a bare suffix. Both fall into {@link #NO_EXTENSION} so the partition holds.
     */
    private static String extensionOf(String relativePath) {
        int slash = relativePath.lastIndexOf('/');
        String name = slash < 0 ? relativePath : relativePath.substring(slash + 1);
        int dot = name.lastIndexOf('.');
        return dot <= 0 ? NO_EXTENSION : name.substring(dot);
    }

    private static <T> List<T> bound(List<T> items) {
        return items.size() <= CoverageCensus.MAX_ITEMS ? List.copyOf(items)
                : List.copyOf(items.subList(0, CoverageCensus.MAX_ITEMS));
    }

    private static io.effective.retrieval.core.api.model.IndexingValidationSummary.Truncation truncation(
            int originalItems, String reason) {
        // BOTH branches state the real counts. Truncation.none() is the EMPTY-list factory — it asserts
        // originalItems == 0, and beside a non-empty list that reads as "nothing was there", which is
        // exactly the confident-empty this feature exists to eliminate and is indistinguishable from a
        // census whose evidence went missing. An untruncated list therefore takes .complete().
        return originalItems <= CoverageCensus.MAX_ITEMS
                ? io.effective.retrieval.core.api.model.IndexingValidationSummary.Truncation
                        .complete(CoverageCensus.MAX_ITEMS, originalItems)
                : io.effective.retrieval.core.api.model.IndexingValidationSummary.Truncation
                        .bounded(CoverageCensus.MAX_ITEMS, originalItems, CoverageCensus.MAX_ITEMS, reason);
    }

    /** Stable extractor-row order (FR-017): by plugin id, not by whatever order the run loaded them in. */
    private static List<PluginStatus> sortedById(List<PluginStatus> statuses) {
        return statuses.stream()
                .sorted(java.util.Comparator.comparing(PluginStatus::pluginId,
                        java.util.Comparator.nullsLast(java.util.Comparator.naturalOrder())))
                .toList();
    }
}
