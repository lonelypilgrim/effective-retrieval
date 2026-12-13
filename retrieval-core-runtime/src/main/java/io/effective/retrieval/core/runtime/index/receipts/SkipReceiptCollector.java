package io.effective.retrieval.core.runtime.index.receipts;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.plugin.skip.SkipCategory;
import io.effective.retrieval.core.api.plugin.skip.SkipReceiptRules;

import java.nio.file.InvalidPathException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * Feature 533 (T016, D6, D7, FR-012, FR-019): one run's skip receipts, filled by the extraction contexts' skip tap.
 *
 * <p>Every diagnostic a context emits is offered here before its budget samples it. {@link SkipReceiptRules}
 * decides whether it is a skip. A skip with a path under the project root becomes a receipt, deduplicated by
 * (plugin, path, code); a skip with no path, or one outside the root, is counted per category as unattributed.
 * Thread-safe: no receipt is lost or doubled if a plugin emits from several threads.
 *
 * <p>Link-phase pathless counts are kept per pass ({@link #linkPass}), apart from the artifact phase's. A link
 * extractor re-runs on every run, incremental ones included, so its counts are never carried from a prior
 * generation, and a pass the coordinator abandons (feature 332's FR-005a re-run) is {@linkplain LinkPass#discard()
 * discarded} so the re-run is not counted on top of it. Receipts that carry a path need neither rule: they are
 * deduplicated by key.
 */
public final class SkipReceiptCollector {

    private final Path root;
    private final ConcurrentHashMap<SkipReceipt.Key, SkipReceipt> receipts = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Map<SkipCategory, AtomicLong>> unattributed = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<LinkPass> linkPasses = new ConcurrentLinkedQueue<>();

    public SkipReceiptCollector(Path projectRoot) {
        this.root = projectRoot.toAbsolutePath().normalize();
    }

    /** The observer to install on the context of {@code pluginId} ({@code ExtractionContext.setSkipObserver}). */
    public Consumer<Diagnostic> observerFor(String pluginId) {
        return diagnostic -> offer(pluginId, diagnostic);
    }

    /**
     * A new link-phase pass of {@code pluginId}: install it as the link context's skip observer. Its pathless
     * counts stay in the pass until it is read, and vanish if it is discarded.
     */
    public LinkPass linkPass(String pluginId) {
        LinkPass pass = new LinkPass(pluginId);
        linkPasses.add(pass);
        return pass;
    }

    /** Offers one emitted diagnostic from an artifact-phase context. Non-skips are ignored. */
    public void offer(String pluginId, Diagnostic diagnostic) {
        offer(pluginId, diagnostic, unattributed);
    }

    private void offer(String pluginId, Diagnostic diagnostic, Map<String, Map<SkipCategory, AtomicLong>> pathless) {
        Optional<SkipCategory> category = SkipReceiptRules.classify(diagnostic);
        if (category.isEmpty()) {
            return;
        }
        Optional<String> path = pathOf(diagnostic, root);
        if (path.isEmpty()) {
            pathless.computeIfAbsent(pluginId, id -> {
                Map<SkipCategory, AtomicLong> counts = new EnumMap<>(SkipCategory.class);
                for (SkipCategory each : SkipCategory.values()) {
                    counts.put(each, new AtomicLong());
                }
                return counts;
            }).get(category.get()).incrementAndGet();
            return;
        }
        SkipReceipt.Key key = new SkipReceipt.Key(pluginId, path.get(), diagnostic.code());
        if (receipts.containsKey(key)) {
            return;
        }
        SkipReceipt receipt = new SkipReceipt(pluginId, path.get(), diagnostic.code(), category.get(),
                SkipReceiptSidecar.normalise(diagnostic.details()));
        receipts.putIfAbsent(receipt.key(), receipt);
    }

    /** The receipts, in {@link SkipReceipt#ORDER}. */
    public List<SkipReceipt> receipts() {
        List<SkipReceipt> out = new ArrayList<>(receipts.values());
        out.sort(SkipReceipt.ORDER);
        return out;
    }

    /** Unattributed skips per category over every plugin and both phases, every category present. */
    public Map<SkipCategory, Long> unattributed() {
        Map<SkipCategory, Long> out = new EnumMap<>(SkipCategory.class);
        for (SkipCategory category : SkipCategory.values()) {
            out.put(category, 0L);
        }
        unattributedByPlugin().values().forEach(counts -> counts.forEach((category, count) ->
                out.merge(category, count, Long::sum)));
        return out;
    }

    /** Unattributed skips per plugin and category, both phases, discarded link passes excluded. */
    public Map<String, Map<SkipCategory, Long>> unattributedByPlugin() {
        Map<String, Map<SkipCategory, Long>> out = linkUnattributedByPlugin();
        addInto(out, unattributed);
        return out;
    }

    /** The link phase's share of {@link #unattributedByPlugin()}: kept passes only. */
    public Map<String, Map<SkipCategory, Long>> linkUnattributedByPlugin() {
        Map<String, Map<SkipCategory, Long>> out = new java.util.TreeMap<>();
        for (LinkPass pass : linkPasses) {
            if (!pass.discarded) {
                addInto(out, pass.pathless);
            }
        }
        return out;
    }

    private static void addInto(Map<String, Map<SkipCategory, Long>> out,
            Map<String, Map<SkipCategory, AtomicLong>> counts) {
        counts.forEach((plugin, byCategory) -> {
            Map<SkipCategory, Long> target = out.computeIfAbsent(plugin, id -> new EnumMap<>(SkipCategory.class));
            byCategory.forEach((category, count) -> {
                if (count.get() > 0) { // the counters start at zero for every category; only a count is a fact
                    target.merge(category, count.get(), Long::sum);
                }
            });
        });
    }

    /** One link extractor's pass over one context: its skips, and whether the coordinator abandoned it. */
    public final class LinkPass implements Consumer<Diagnostic> {
        private final String pluginId;
        private final ConcurrentHashMap<String, Map<SkipCategory, AtomicLong>> pathless = new ConcurrentHashMap<>();
        private volatile boolean discarded;

        private LinkPass(String pluginId) {
            this.pluginId = pluginId;
        }

        @Override
        public void accept(Diagnostic diagnostic) {
            offer(pluginId, diagnostic, pathless);
        }

        /**
         * Drops this pass's pathless counts: the coordinator abandoned it and re-runs the extractor. Its path
         * receipts stay, because the re-run walks every file the abandoned pass did and re-emits them.
         */
        public void discard() {
            discarded = true;
        }
    }

    /**
     * D7's path rule: a string {@code details.path}, else {@code sourceLocation}; separators become {@code /}; an
     * absolute path under the root, or a relative one that stays under it, becomes project-relative. Anything else,
     * a blank, or a path that escapes the root, is empty.
     */
    static Optional<String> pathOf(Diagnostic diagnostic, Path root) {
        Object detail = diagnostic.details() == null ? null : diagnostic.details().get("path");
        String raw = detail instanceof String text ? text : diagnostic.sourceLocation();
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        try {
            Path candidate = Path.of(raw.replace('\\', '/'));
            Path resolved = (candidate.isAbsolute() ? candidate : root.resolve(candidate)).normalize();
            if (!resolved.startsWith(root) || resolved.equals(root)) {
                return Optional.empty();
            }
            return Optional.of(root.relativize(resolved).toString().replace('\\', '/'));
        } catch (InvalidPathException ex) {
            return Optional.empty();
        }
    }
}
