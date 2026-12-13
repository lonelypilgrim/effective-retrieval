package io.effective.retrieval.graph.snapshot;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.graph.snapshot.testutil.MigrationFixtures;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 343 — synthetic {@code calls} edges carrying arbitrary combinations of the two facet keys.
 *
 * <p>Hand-built links are REQUIRED here, not a convenience. Two of the SC-010 matrix rows (a hop labelled
 * on only one axis) and the {@code method-ref ∧ may} interaction cell are produced by NO lane in the
 * extractor — the contract's own lane table has exactly one {@code method-ref} row and it is {@code must},
 * and exactly two {@code may} rows and both are {@code direct}. Those cells cannot be harvested from a real
 * corpus and must be constructed.
 *
 * <p>Everything else about these links matches the shipped fixture shape (id scheme, evidence, confidence)
 * so a filtering difference cannot be confused with a fixture difference.
 */
final class CallsFacetFixtures {

    static final String FORM = "invocationForm";
    static final String BAND = "targetResolution";
    static final String DIRECT = "direct";
    static final String METHOD_REF = "method-ref";
    static final String MUST = "must";
    static final String MAY = "may";

    private CallsFacetFixtures() {
    }

    /** A {@code calls} edge whose facet keys are set exactly as given; a null value OMITS that key. */
    static Link calls(String source, String target, String form, String band) {
        Map<String, Object> fields = new LinkedHashMap<>();
        // Sibling 084 keys are always present, so an "unlabelled" fixture link is unlabelled on the FACET
        // axes specifically rather than being an empty-map link the policy could short-circuit on.
        fields.put("callKind", "method");
        fields.put("candidateCount", 1);
        if (form != null) {
            fields.put(FORM, form);
        }
        if (band != null) {
            fields.put(BAND, band);
        }
        return link(source, target, "calls", Confidence.INFERRED, fields);
    }

    /** The shipped default-walk shape: kept on both axes. */
    static Link directMust(String source, String target) {
        return calls(source, target, DIRECT, MUST);
    }

    /** Dropped by the form axis only. */
    static Link methodRefMust(String source, String target) {
        return calls(source, target, METHOD_REF, MUST);
    }

    /** Dropped by the must/may axis only. */
    static Link directMay(String source, String target) {
        return calls(source, target, DIRECT, MAY);
    }

    /** A pre-343 link: no facet keys at all. Must be KEPT on both axes. */
    static Link unlabelled(String source, String target) {
        return calls(source, target, null, null);
    }

    static Link overrides(String source, String target) {
        return link(source, target, "overrides", Confidence.EXACT, Map.of());
    }

    /** A non-{@code calls} edge — the policy must never consult it whatever its fields say. */
    static Link injects(String source, String target) {
        Map<String, Object> fields = new LinkedHashMap<>();
        // Deliberately carries facet-shaped values on a non-calls type: a policy that keyed on the FIELDS
        // rather than on the link TYPE would drop this edge, which nothing in the contract permits.
        fields.put(FORM, METHOD_REF);
        fields.put(BAND, MAY);
        return link(source, target, "injects", Confidence.EXACT, fields);
    }

    static Link link(String source, String target, String type, Confidence confidence,
            Map<String, Object> fields) {
        Evidence evidence = new Evidence("graph-test", "src/Graph.java", 1, 1, source + " -> " + target,
                "fixture", confidence);
        return new Link(source + "|" + type + "|" + target, source, target, type, confidence, "fixture",
                Map.copyOf(fields), "graph-test", "generation-1", List.of(evidence));
    }

    static GraphSnapshot snapshot(List<Link> links) {
        Set<String> seen = new LinkedHashSet<>();
        for (Link l : links) {
            seen.add(l.sourceId());
            seen.add(l.targetId());
        }
        List<Artifact> artifacts = seen.stream().map(MigrationFixtures::artifact).toList();
        return new GraphSnapshotStore().build("generation-1", "generation-1", artifacts, links);
    }
}
