package io.effective.retrieval.core.runtime.index.receipts;

import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.LinkContext;

import java.nio.file.Path;
import java.util.Collection;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Feature 533 (T019): what one index run records for its receipt set while it extracts. The skip collector is
 * installed on every artifact and link context; the produced-path map records, at the moment a plugin's artifacts
 * are added, which plugin produced from which file (an artifact's {@code producer} string is not always its plugin's
 * id, feature 355, so it cannot be recovered afterwards).
 */
public final class ReceiptTap {

    private final SkipReceiptCollector collector;
    private final ConcurrentHashMap<String, Set<String>> producedBy = new ConcurrentHashMap<>();
    // Weak keys: a finished link context (with its artifact list and consulted keys) must not live until the run's
    // publish, the heap peak (final review r2). LinkContext keeps Object's identity equals, so lookup is by identity,
    // and the pass never references its context, so an entry goes as soon as the coordinator drops the context.
    private final Map<LinkContext, SkipReceiptCollector.LinkPass> linkPasses =
            Collections.synchronizedMap(new WeakHashMap<>());

    public ReceiptTap(Path projectRoot) {
        this.collector = new SkipReceiptCollector(projectRoot);
    }

    /** Routes every diagnostic an artifact-phase {@code context} emits for {@code pluginId} to the collector. */
    public void install(ExtractionContext context, String pluginId) {
        context.setSkipObserver(collector.observerFor(pluginId));
    }

    /** Routes every diagnostic a link-phase {@code context} emits for {@code pluginId} into a new link pass. */
    public void installLink(LinkContext context, String pluginId) {
        SkipReceiptCollector.LinkPass pass = collector.linkPass(pluginId);
        linkPasses.put(context, pass);
        context.setSkipObserver(pass);
    }

    /**
     * The coordinator abandoned {@code context}'s pass and re-runs the extractor on a fresh context (feature 332,
     * FR-005a): the abandoned pass's pathless counts are dropped so the re-run is not counted on top of them.
     */
    public void discard(LinkContext context) {
        SkipReceiptCollector.LinkPass pass = linkPasses.remove(context);
        if (pass != null) {
            pass.discard();
        }
    }

    /** Records that {@code pluginId} produced artifacts from {@code paths}; null and blank paths are ignored. */
    public void produced(String pluginId, Collection<String> paths) {
        if (paths == null) {
            return;
        }
        for (String path : paths) {
            if (path != null && !path.isBlank()) {
                producedBy.computeIfAbsent(path, ignored -> ConcurrentHashMap.newKeySet()).add(pluginId);
            }
        }
    }

    public SkipReceiptCollector collector() {
        return collector;
    }

    /** Path to the plugins that produced from it this run, sorted. */
    public Map<String, Set<String>> producedBy() {
        Map<String, Set<String>> out = new TreeMap<>();
        producedBy.forEach((path, plugins) -> out.put(path, new TreeSet<>(plugins)));
        return out;
    }
}
