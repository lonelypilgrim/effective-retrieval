package io.effective.retrieval.core.runtime.impact.multi;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ImpactHop;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Feature 531 (FR-005, FR-006, FR-007, FR-009): merges the full pre-pagination contributions of several
 * {@code impact} origins into one row list. Pure: it reads only its arguments.
 */
public final class OriginMerge {

    /**
     * One origin's full, sorted, enriched dependent list (exactly what a single-origin call computes) and the
     * per-origin walk diagnostics (budget, depth, cycle, member roll-up).
     */
    public record Contribution(String origin, List<ImpactHop> rows, List<Diagnostic> diagnostics) {
        public Contribution {
            rows = List.copyOf(rows);
            diagnostics = diagnostics == null ? List.of() : List.copyOf(diagnostics);
        }
    }

    /**
     * The merged rows (each carrying {@code reachedFrom}, sorted by {@code order}); per origin, the other origins
     * whose contribution contains it (ascending); the diagnostics aggregated per code; and whether every
     * contribution's full list was empty (the only case an honest zero may be stated).
     */
    public record Result(List<ImpactHop> rows, Map<String, List<String>> reachedBy, List<Diagnostic> diagnostics,
            boolean everyContributionEmpty) {
    }

    private OriginMerge() {
    }

    /**
     * @param contributions one per resolved origin, in ascending origin id order
     * @param originSet     every resolved origin id; none of them is a row
     * @param order         the single-origin row order (distance, kind tier, id)
     */
    public static Result merge(List<Contribution> contributions, Set<String> originSet, Comparator<ImpactHop> order) {
        Map<String, ImpactHop> nearest = new LinkedHashMap<>();
        Map<String, List<String>> reachedFrom = new LinkedHashMap<>();
        Map<String, Set<String>> reachedBy = new TreeMap<>();
        boolean everyEmpty = true;
        for (Contribution contribution : contributions) {
            everyEmpty &= contribution.rows().isEmpty();
            for (ImpactHop row : contribution.rows()) {
                String id = row.artifactId();
                if (originSet.contains(id)) {
                    if (!id.equals(contribution.origin())) { // FR-007: reachedBy names OTHER origins only
                        reachedBy.computeIfAbsent(id, k -> new TreeSet<>()).add(contribution.origin());
                    }
                    continue;
                }
                ImpactHop kept = nearest.get(id);
                if (kept == null || row.hopDistance() < kept.hopDistance()) {
                    nearest.put(id, row);
                    reachedFrom.put(id, new ArrayList<>(List.of(contribution.origin())));
                } else if (row.hopDistance() == kept.hopDistance()) {
                    reachedFrom.get(id).add(contribution.origin());
                }
            }
        }
        List<ImpactHop> rows = new ArrayList<>(nearest.size());
        nearest.forEach((id, row) -> rows.add(row.withReachedFrom(reachedFrom.get(id))));
        rows.sort(order);
        Map<String, List<String>> reachedByLists = new TreeMap<>();
        reachedBy.forEach((origin, by) -> reachedByLists.put(origin, List.copyOf(by)));
        return new Result(List.copyOf(rows), reachedByLists, aggregate(contributions), everyEmpty);
    }

    /**
     * FR-009: one diagnostic per code, in first-seen order. It keeps the first occurrence's severity, remedy and
     * details (so {@code impact.depth_limit_reached} keeps {@code maxDepth}), lists every affected origin
     * ascending (at most the origin cap) and states the count.
     */
    private static List<Diagnostic> aggregate(List<Contribution> contributions) {
        Map<String, Diagnostic> first = new LinkedHashMap<>();
        Map<String, Set<String>> affected = new LinkedHashMap<>();
        for (Contribution contribution : contributions) {
            for (Diagnostic diagnostic : contribution.diagnostics()) {
                first.putIfAbsent(diagnostic.code(), diagnostic);
                Set<String> origins = affected.computeIfAbsent(diagnostic.code(), k -> new TreeSet<>());
                origins.add(contribution.origin());
            }
        }
        List<Diagnostic> out = new ArrayList<>(first.size());
        first.forEach((code, diagnostic) -> {
            List<String> origins = List.copyOf(affected.get(code));
            if (origins.size() == 1) {
                out.add(diagnostic);
                return;
            }
            out.add(new Diagnostic(code, diagnostic.severity(),
                    diagnostic.message() + " (and " + (origins.size() - 1) + " more; " + origins.size()
                            + " origins affected)",
                    origins.subList(0, Math.min(origins.size(), ORIGIN_LIMIT)), diagnostic.sourceLocation(),
                    diagnostic.evidence(), diagnostic.recommendedAction(), diagnostic.generationId(),
                    diagnostic.producer(), diagnostic.details()));
        });
        return List.copyOf(out);
    }

    private static final int ORIGIN_LIMIT = io.effective.retrieval.core.api.model.ImpactOrigins.ORIGIN_CAP;
}
