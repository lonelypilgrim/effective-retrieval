package io.effective.retrieval.core.runtime.index.receipts;

import io.effective.retrieval.core.api.plugin.sdk.FileSelector;
import io.effective.retrieval.core.api.plugin.skip.SkipCategory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Feature 533 (T019, T020, T021, D7, D9, D10): the run's receipt set, assembled from what it recorded and, on an
 * incremental run, from the prior generation's set.
 *
 * <p><b>Full run.</b> The receipts and unattributed counts are exactly what the run's contexts emitted; the
 * inventory is the walk, with this run's producers and every resolved type domain's matches.
 *
 * <p><b>Incremental run (D10).</b> The prior set must verify; if it does not, no set is published (never a fresh
 * subset that looks complete) and the caller records {@link ReceiptSummary#CARRY_FORWARD_UNAVAILABLE}. Otherwise,
 * for a per-file-safe plugin q, a prior receipt (q, p, c) and q's prior "produced from p" carry forward when p is
 * unchanged and no fresh receipt (q, p, c) exists. A plugin that re-extracts every file (unsafe) is entirely fresh.
 *
 * <p><b>Feature 164 skip-reuse (T020).</b> A skipped unsafe plugin ran no extractor this run; its whole prior
 * extraction was reused because nothing in its domain changed. Its stored diagnostics are only the budget's
 * samples, so re-offering them would undercount; its prior receipts, produced paths and artifact-phase unattributed
 * counts carry forward instead, for every path that is not changed or deleted. Its link extractors still run, so
 * their pathless counts are this run's, never the prior's added to them.
 */
public final class ReceiptAssembly {

    private ReceiptAssembly() {
    }

    /** What an incremental run knows about its prior generation. */
    public record Incremental(Optional<ReceiptSet> prior, Set<String> unchanged, Set<String> changedOrDeleted,
                              Set<String> safeProducers, Set<String> reusedPlugins) {
        public Incremental {
            prior = prior == null ? Optional.empty() : prior;
            unchanged = Set.copyOf(unchanged == null ? Set.of() : unchanged);
            changedOrDeleted = Set.copyOf(changedOrDeleted == null ? Set.of() : changedOrDeleted);
            safeProducers = Set.copyOf(safeProducers == null ? Set.of() : safeProducers);
            reusedPlugins = Set.copyOf(reusedPlugins == null ? Set.of() : reusedPlugins);
        }
    }

    /**
     * @param walkedPaths every path the run's walk accepted, outside the tool's own workspace
     * @param typeDomains each active plugin's resolved domain; an active plugin without one is undetermined
     * @param activePluginIds the run's active plugins
     * @param incremental null on a full run
     * @return the set, or empty when an incremental run could not carry the prior set forward
     */
    public static Optional<ReceiptSet> assemble(Collection<String> walkedPaths,
            Map<String, FileSelector> typeDomains, Collection<String> activePluginIds, ReceiptTap tap,
            Incremental incremental) {
        return assemble(walkedPaths, typeDomains, activePluginIds, tap, incremental, Map.of());
    }

    public static Optional<ReceiptSet> assemble(Collection<String> walkedPaths,
            Map<String, FileSelector> typeDomains, Collection<String> activePluginIds, ReceiptTap tap,
            Incremental incremental, Map<String, Set<String>> suffixes) {
        if (incremental != null && incremental.prior().isEmpty()) {
            return Optional.empty();
        }
        Map<String, FileSelector> domains = typeDomains == null ? Map.of() : typeDomains;
        TreeSet<String> undetermined = new TreeSet<>();
        for (String plugin : activePluginIds) {
            if (!domains.containsKey(plugin)) {
                undetermined.add(plugin);
            }
        }

        List<SkipReceipt> receipts = new ArrayList<>(tap.collector().receipts());
        Map<String, Map<SkipCategory, Long>> unattributed = new TreeMap<>(tap.collector().unattributedByPlugin());
        Map<String, Map<SkipCategory, Long>> linkUnattributed = tap.collector().linkUnattributedByPlugin();
        Map<String, Set<String>> produced = new TreeMap<>(tap.producedBy());

        if (incremental != null) {
            ReceiptSet prior = incremental.prior().orElseThrow();
            Set<SkipReceipt.Key> fresh = new HashSet<>();
            receipts.forEach(receipt -> fresh.add(receipt.key()));
            for (SkipReceipt receipt : prior.receipts()) {
                if (carries(receipt.pluginId(), receipt.path(), incremental) && !fresh.contains(receipt.key())) {
                    receipts.add(receipt);
                }
            }
            prior.inventory().forEach((path, row) -> {
                for (String plugin : row.producedBy()) {
                    if (carries(plugin, path, incremental)) {
                        produced.computeIfAbsent(path, ignored -> new TreeSet<>()).add(plugin);
                    }
                }
            });
            // A reused plugin's artifact phase did not run, so its prior artifact-phase pathless counts carry. Its
            // link phase did run, so the prior link share is replaced by this run's, never added to it.
            prior.unattributedByPlugin().forEach((plugin, counts) -> {
                if (incremental.reusedPlugins().contains(plugin)) {
                    Map<SkipCategory, Long> priorLink = prior.linkUnattributedByPlugin().getOrDefault(plugin, Map.of());
                    Map<SkipCategory, Long> merged = new EnumMap<>(SkipCategory.class);
                    merged.putAll(unattributed.getOrDefault(plugin, Map.of()));
                    counts.forEach((category, count) ->
                            merged.merge(category, count - priorLink.getOrDefault(category, 0L), Long::sum));
                    unattributed.put(plugin, merged);
                }
            });
        }

        TreeMap<String, ReceiptSet.InventoryRow> inventory = new TreeMap<>();
        TreeSet<String> paths = new TreeSet<>(walkedPaths);
        receipts.forEach(receipt -> paths.add(receipt.path()));
        for (String path : paths) {
            TreeSet<String> matched = new TreeSet<>();
            domains.forEach((plugin, domain) -> {
                if (domain.accepts(path)) {
                    matched.add(plugin);
                }
            });
            inventory.put(path, new ReceiptSet.InventoryRow(new TreeSet<>(produced.getOrDefault(path, Set.of())), matched));
        }
        return Optional.of(new ReceiptSet(undetermined, inventory, receipts, unattributed, linkUnattributed, suffixes));
    }

    private static boolean carries(String plugin, String path, Incremental incremental) {
        if (incremental.reusedPlugins().contains(plugin)) {
            return !incremental.changedOrDeleted().contains(path);
        }
        return incremental.safeProducers().contains(plugin) && incremental.unchanged().contains(path);
    }
}
