package io.effective.retrieval.core.runtime.index.receipts;

import io.effective.retrieval.core.api.plugin.skip.SkipCategory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Feature 533 (T017, D7, D9, data model): one generation's receipt set, the content of the sidecar.
 *
 * <p>The set carries no generation id: the census's {@code sidecarSha256} binds it to its generation, and leaving
 * the id out keeps the bytes identical when a rebuild of unchanged content publishes under a new generation.
 *
 * <p>The inventory holds every walked path, with the plugins that produced an artifact from it and the plugins whose
 * type domain matched it, so a lookup can tell "processed, nothing found" from "never in scope" without touching the
 * filesystem. Every receipt's path is in the inventory: a receipt for a path the walk did not keep gets an empty row.
 *
 * @param undeterminedDomainPlugins plugins whose type domain could not be resolved (lookup answers MATCH_UNKNOWN)
 * @param inputSuffixes necessary input suffixes for otherwise undetermined domains
 * @param inventory walked path to its row, sorted by path
 * @param receipts sorted by {@link SkipReceipt#ORDER}, unique by identity
 * @param unattributedByPlugin skips with no path under the root, per plugin and category, both phases
 * @param linkUnattributedByPlugin the link phase's share of {@code unattributedByPlugin}. Link extractors re-run on
 *        every run, so an incremental run never carries this share; it carries only the rest (the artifact phase's)
 *        for a plugin whose extraction it reused. Never larger than the total it is a share of.
 */
public record ReceiptSet(
        SortedSet<String> undeterminedDomainPlugins,
        TreeMap<String, InventoryRow> inventory,
        List<SkipReceipt> receipts,
        Map<String, Map<SkipCategory, Long>> unattributedByPlugin,
        Map<String, Map<SkipCategory, Long>> linkUnattributedByPlugin,
        Map<String, Set<String>> inputSuffixes) {

    public ReceiptSet(SortedSet<String> undeterminedDomainPlugins, TreeMap<String, InventoryRow> inventory,
            List<SkipReceipt> receipts, Map<String, Map<SkipCategory, Long>> unattributedByPlugin,
            Map<String, Map<SkipCategory, Long>> linkUnattributedByPlugin) {
        this(undeterminedDomainPlugins, inventory, receipts, unattributedByPlugin, linkUnattributedByPlugin, Map.of());
    }

    /** A set with no link-phase share. */
    public ReceiptSet(SortedSet<String> undeterminedDomainPlugins, TreeMap<String, InventoryRow> inventory,
            List<SkipReceipt> receipts, Map<String, Map<SkipCategory, Long>> unattributedByPlugin) {
        this(undeterminedDomainPlugins, inventory, receipts, unattributedByPlugin, Map.of());
    }

    /** One walked path: who produced from it and whose domain matched it. */
    public record InventoryRow(SortedSet<String> producedBy, SortedSet<String> matchedBy) {
        public static final InventoryRow EMPTY = new InventoryRow(new TreeSet<>(), new TreeSet<>());

        public InventoryRow {
            producedBy = Collections.unmodifiableSortedSet(new TreeSet<>(producedBy == null ? List.of() : producedBy));
            matchedBy = Collections.unmodifiableSortedSet(new TreeSet<>(matchedBy == null ? List.of() : matchedBy));
        }
    }

    public ReceiptSet {
        undeterminedDomainPlugins = Collections.unmodifiableSortedSet(
                new TreeSet<>(undeterminedDomainPlugins == null ? List.of() : undeterminedDomainPlugins));
        Map<String, Set<String>> exclusions = new TreeMap<>();
        for (String plugin : undeterminedDomainPlugins) {
            Set<String> suffixes = inputSuffixes.get(plugin);
            if (suffixes != null && !suffixes.isEmpty()
                    && suffixes.stream().allMatch(s -> s != null && s.matches("[.][A-Za-z0-9_-]+"))) {
                exclusions.put(plugin, Collections.unmodifiableSortedSet(new TreeSet<>(suffixes)));
            }
        }
        inputSuffixes = Collections.unmodifiableMap(exclusions);
        List<SkipReceipt> sorted = new ArrayList<>(receipts == null ? List.of() : receipts);
        sorted.sort(SkipReceipt.ORDER);
        for (int i = 1; i < sorted.size(); i++) {
            if (sorted.get(i).key().equals(sorted.get(i - 1).key())) {
                throw new IllegalArgumentException("duplicate receipt " + sorted.get(i).key());
            }
        }
        receipts = List.copyOf(sorted);
        TreeMap<String, InventoryRow> rows = new TreeMap<>(inventory == null ? Map.of() : inventory);
        for (SkipReceipt receipt : receipts) {
            rows.putIfAbsent(receipt.path(), InventoryRow.EMPTY);
        }
        inventory = rows;
        unattributedByPlugin = positive(unattributedByPlugin);
        linkUnattributedByPlugin = positive(linkUnattributedByPlugin);
        Map<String, Map<SkipCategory, Long>> totals = unattributedByPlugin;
        linkUnattributedByPlugin.forEach((plugin, counts) -> counts.forEach((category, count) -> {
            if (count > totals.getOrDefault(plugin, Map.of()).getOrDefault(category, 0L)) {
                throw new IllegalArgumentException("link-phase unattributed " + plugin + "/" + category.wire()
                        + " exceeds the total it is a share of");
            }
        }));
    }

    /** Per plugin and category, positive counts only, sorted by plugin. */
    private static Map<String, Map<SkipCategory, Long>> positive(Map<String, Map<SkipCategory, Long>> counts) {
        TreeMap<String, Map<SkipCategory, Long>> out = new TreeMap<>();
        (counts == null ? Map.<String, Map<SkipCategory, Long>>of() : counts).forEach((plugin, byCategory) -> {
            EnumMap<SkipCategory, Long> copy = new EnumMap<>(SkipCategory.class);
            byCategory.forEach((category, count) -> {
                if (count != null && count > 0) {
                    copy.put(category, count);
                }
            });
            if (!copy.isEmpty()) {
                out.put(plugin, Collections.unmodifiableMap(copy));
            }
        });
        return Collections.unmodifiableMap(out);
    }

    /** Every plugin id the set names, sorted: the sidecar's index table. */
    public List<String> plugins() {
        TreeSet<String> ids = new TreeSet<>(undeterminedDomainPlugins);
        inventory.values().forEach(row -> {
            ids.addAll(row.producedBy());
            ids.addAll(row.matchedBy());
        });
        receipts.forEach(receipt -> ids.add(receipt.pluginId()));
        ids.addAll(unattributedByPlugin.keySet());
        return List.copyOf(ids);
    }

    /** Unattributed skips per category over every plugin, every category present. */
    public Map<SkipCategory, Long> unattributedTotals() {
        EnumMap<SkipCategory, Long> totals = new EnumMap<>(SkipCategory.class);
        for (SkipCategory category : SkipCategory.values()) {
            totals.put(category, 0L);
        }
        unattributedByPlugin.values().forEach(counts -> counts.forEach((category, count) ->
                totals.merge(category, count, Long::sum)));
        return totals;
    }

    /** Distinct receipt paths per plugin: each extractor row's {@code skippedFileCount}. */
    public Map<String, Integer> skippedFileCountByPlugin() {
        Map<String, TreeSet<String>> paths = new TreeMap<>();
        receipts.forEach(receipt -> paths.computeIfAbsent(receipt.pluginId(), id -> new TreeSet<>()).add(receipt.path()));
        Map<String, Integer> counts = new TreeMap<>();
        paths.forEach((plugin, set) -> counts.put(plugin, set.size()));
        return counts;
    }
}
