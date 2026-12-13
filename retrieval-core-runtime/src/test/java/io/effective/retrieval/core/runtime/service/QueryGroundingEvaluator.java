package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.Artifact;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Feature 369 (FR-005, FR-006) — the C-B evaluator: does a query's distinctive-token set resolve
 * against the artifact vocabulary of one named generation?
 *
 * <p><strong>Measurement/test scope, never {@code src/main}.</strong> FR-006(c) requires it, and it
 * is what keeps SC-010's zero-production-diff assertion mechanical on the two no-ship branches.
 *
 * <p><strong>The split is a CALL into production, never a re-implementation</strong> (FR-006a):
 * {@link Bm25SuppressionPolicy#distinctiveQueryTokens(String)} ({@code :316-320}), whose
 * {@code LinkedHashSet} makes "ordered list" well-defined. The applied stop set is read directly
 * from the package-private {@code GENERIC_TOKENS} constant ({@code :69-70}) — a read, not a
 * transcription, which is what makes FR-014's "recorded verbatim" true rather than asserted. Both
 * are why this class lives in this package.
 *
 * <p><strong>Resolution is the EQUALITY branches only</strong> of the production probe
 * {@code RetrievalService.match(Artifact, String)}: lowercased equality against {@code id}
 * ({@code MatchPhase.EXACT}) or against {@code name} / {@code qualifiedName}
 * ({@code MatchPhase.PROBE} at score 1.0). <strong>The containment branch immediately after it
 * (PROBE @ 0.85) is EXCLUDED.</strong> Containment would let {@code order} resolve against
 * {@code OrderService}, {@code OrderType}, {@code OrderFrequency} — a substring test true of almost
 * any token. Excluding it makes <em>fewer</em> tokens resolve, which <em>raises</em> both {@code FA}
 * and {@code GF}: the conservative direction, chosen before any measurement, and it moves the
 * numbers against the ship.
 *
 * <p>Line citations are deliberately absent above. The pre-registration froze this predicate at
 * {@code RetrievalService.java:2281-2290} / {@code :2291-2293}, and this feature's OWN ship then
 * added eleven lines earlier in that file and moved it to {@code :2292-2301} / {@code :2302-2304}
 * without changing one byte of it. The frozen text is correct for the tree it was written at and is
 * never edited; live references name the construct instead, and the record stamp is DERIVED at emit
 * time ({@code QueryGroundingBatch#predicateVersion}).
 *
 * <p><strong>It lowercases with the same no-arg {@link String#toLowerCase()} production uses</strong>
 * — not {@code Locale.ROOT} — so the differential
 * oracle is exact rather than approximately exact, and it stamps {@link #jvmDefaultLocale()} so the
 * one locale-sensitive divergence is visible in the record rather than inferred later.
 *
 * <p><strong>It ignores {@code kindFilter}, {@code maxResults}, paging and the response budget</strong>
 * (FR-005), and that is structural: it never touches a served page. C-B is a property of the query
 * and the vocabulary. A {@code kindFilter} that removes the only identity anchor is precisely C-A's
 * spurious fire mode, and C-B is the candidate that does not have it.
 */
public final class QueryGroundingEvaluator {

    /** One token's verdict. {@code branch} is null iff {@code resolved} is false. */
    public record Resolution(boolean resolved, String artifactId, String branch) {
        static Resolution unresolved() {
            return new Resolution(false, null, null);
        }
    }

    private final List<Artifact> vocabulary;
    private final Bm25SuppressionPolicy policy = new Bm25SuppressionPolicy();

    public QueryGroundingEvaluator(List<Artifact> vocabulary) {
        this.vocabulary = List.copyOf(vocabulary);
    }

    /** FR-006(a): the production split, called — never re-coded. Ordered, as a {@code LinkedHashSet}. */
    public List<String> distinctiveTokens(String query) {
        return new ArrayList<>(policy.distinctiveQueryTokens(query));
    }

    /** FR-014: the applied stop set, READ from the production constant and recorded verbatim. */
    public Set<String> genericTokens() {
        return new LinkedHashSet<>(Bm25SuppressionPolicy.GENERIC_TOKENS);
    }

    /** The locale {@code String.toLowerCase()} ran under, stamped on every record (research D-3). */
    public static String jvmDefaultLocale() {
        return Locale.getDefault().toString();
    }

    /**
     * The equality predicate, containment excluded. Returns the FIRST matching artifact in
     * vocabulary order, so the verdict is deterministic for a given index.
     */
    public Resolution resolve(String token) {
        if (token == null) {
            return Resolution.unresolved();
        }
        for (Artifact artifact : vocabulary) {
            if (artifact.id() != null && artifact.id().toLowerCase().equals(token)) {
                return new Resolution(true, artifact.id(), "id");
            }
        }
        if (token.isBlank()) {
            return Resolution.unresolved();
        }
        for (Artifact artifact : vocabulary) {
            String name = artifact.name() == null ? "" : artifact.name().toLowerCase();
            if (name.equals(token)) {
                return new Resolution(true, artifact.id(), "name");
            }
            String qualified = artifact.qualifiedName() == null
                    ? "" : artifact.qualifiedName().toLowerCase();
            if (qualified.equals(token)) {
                return new Resolution(true, artifact.id(), "qualifiedName");
            }
        }
        return Resolution.unresolved();
    }

    public boolean resolves(String token) {
        return resolve(token).resolved();
    }

    /** Every token's verdict, in the split's order. A token is never silently omitted. */
    public Map<String, Resolution> resolveAll(List<String> tokens) {
        Map<String, Resolution> out = new LinkedHashMap<>();
        for (String token : tokens) {
            out.put(token, resolve(token));
        }
        return out;
    }

    /**
     * FR-005: <strong>non-empty AND none resolve</strong>. The non-emptiness conjunct is not
     * decoration — {@code distinctiveQueryTokens} returns the empty set for a blank query and for one
     * whose only tokens are stop-set members, and "zero of zero resolved" is vacuously true. A fire
     * there would be C-B asserting that its vocabulary lacks the question while having examined no
     * token at all: an FR-002 violation and an inflation of both rates. The empty case is a silence
     * and is counted in the denominator (US4 cell 8).
     */
    public boolean cbFired(List<String> tokens, Map<String, Resolution> resolutions) {
        return !tokens.isEmpty() && tokens.stream().noneMatch(t -> resolutions.get(t).resolved());
    }

    /**
     * The UNIVERSAL predicate FR-005 rejected: non-empty and <em>at least one</em> token unresolved.
     * <strong>Published, decides nothing</strong> (P-10). It exists so the claim that the universal
     * form measures nothing is a measured observation rather than the assertion P-10 withdrew, and
     * it carries US4 cell 5 as an inequality on a named record rather than as a rate.
     */
    public boolean cbFiredUniversal(List<String> tokens, Map<String, Resolution> resolutions) {
        return !tokens.isEmpty() && tokens.stream().anyMatch(t -> !resolutions.get(t).resolved());
    }
}
