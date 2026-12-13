package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.core.api.model.ConfigPropertyRoles;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.MatchPhase;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.index.lucene.CamelCaseTokenExpander;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Feature 133: pure, deterministic, read-time negative-control / wrong-kind precision policy.
 *
 * <p>A BM25 ("query-local text") match carries the matched artifact's own intrinsic extraction
 * confidence (e.g. {@code EXACT}) and self-normalizes its score to {@code 1.0}, so a nonsense
 * identifier ({@code NoSuchOpenmrsMethodXYZ}) or a wrong-kind query returns confident-looking false
 * positives. This policy runs on the FULL candidate list and, when that list is ENTIRELY BM25:
 * <ul>
 *   <li>drops rows lacking <b>genuine query-token support</b> (no significant query token appears as
 *       a whole identifier token of the row's {@code name}/{@code qualifiedName}); and</li>
 *   <li>caps surviving rows' reported confidence to {@link Confidence#HEURISTIC} (the match is
 *       lexical, not exact — the intrinsic band must not leak).</li>
 * </ul>
 * A candidate list with ANY exact/probe/fact (non-BM25) row is returned unchanged. When the caller
 * opts in via {@code includeFuzzyMatches}, all BM25 rows are returned (still capped to
 * {@code HEURISTIC}) and nothing is suppressed — the existing {@code bm25_false_positive_risk}
 * advisory still fires upstream.
 *
 * <p>Tokenization reuses {@link CamelCaseTokenExpander} as a plain STRING splitter, applied to both
 * sides of its own comparison — the query and each row's {@code name}/{@code qualifiedName}. It is
 * therefore self-consistent whatever the index holds.
 *
 * <p><b>Correction (feature 351).</b> This sentence used to call that class "the index-time
 * splitter". It was not: before 351 the expander ran at query time only and nothing on the write
 * path called it. The predicate below was never consistent "with how artifacts were indexed" — it
 * was consistent with itself, which is what actually makes it sound. Under
 * {@code tokenization: identifier-aware} the index IS split, by {@code IdentifierAnalyzers}, and
 * this class is still not on that path: it filters already-ranked rows and contributes no Lucene
 * {@code Term}, so it cannot make the executed clause set disagree with {@code matchedTokens}.
 *
 * <p>There is a real interaction, and it is measured rather than guarded against: identifier-aware
 * mode surfaces a larger BM25 candidate set, so this policy sees more rows and drops more in
 * absolute terms. That is the end-to-end effect feature 351's Gate B measures, not a hidden second
 * variable.
 *
 * <p>Corpus-agnostic: no domain word lists; a token counts iff it is length &ge; 2 (empty stop set).
 * NOT field-aware ranking (not 092/BM25F).
 */
public final class Bm25SuppressionPolicy {

    /**
     * Feature 137 (US1): suppression applies ONLY to these code-identifier kind prefixes — the
     * camelCase/dotted-FQN-scatter-prone family whose {@code searchableText} carries the package path. Any
     * other kind (liquibase.changeset, db.table, config.property, spring.bean, …) is matched on real
     * content and is never suppressed. Intentionally java-only today; widen when a non-java (js/kotlin)
     * benchmark proves the same false-positive pathology.
     */
    static final List<String> SUPPRESSIBLE_KIND_PREFIXES = List.of("java.", "test.");

    /**
     * Feature 137 (US2): generic identifier-noise split tokens that are NOT distinctive support — a row
     * supported ONLY by one of these (e.g. "method") is treated as unsupported. Small, generic,
     * language-neutral; whole compound identifier tokens (e.g. "savePatient", "getName") are never members,
     * so genuine identifier searches are unaffected. A CONSTANT (not configurable) to preserve determinism
     * and corpus-agnosticism.
     */
    static final Set<String> GENERIC_TOKENS = Set.of(
            "get", "set", "is", "has", "method", "name", "class", "type", "value", "id");

    /**
     * Feature 472 (FR-005a/FR-007, plan D7): the stored literal content of a batch of rows
     * ({@code SearchLiteralFields}: body literals, annotation values, initializers), keyed by artifact id.
     * It never holds the row's identity or structure, so a package, kind or type FQN is never support.
     * An id absent from the answer, or mapped to null, has no verbatim support.
     */
    @FunctionalInterface
    public interface LiteralTextLookup {
        /** No texts: the pre-472 policy. Main code must not use it (Bm25SuppressionPolicySiteGuardTest). */
        LiteralTextLookup NONE = artifactIds -> Map.of();

        Map<String, String> literalTexts(Collection<String> artifactIds);
    }

    private final LiteralTextLookup textLookup;

    /** The pre-472 policy (no verbatim support). For tests with no index; main code passes a lookup. */
    public Bm25SuppressionPolicy() {
        this(LiteralTextLookup.NONE);
    }

    /** Feature 472: a policy that may keep a row on a composite query token in its literal content. */
    public Bm25SuppressionPolicy(LiteralTextLookup textLookup) {
        this.textLookup = Objects.requireNonNull(textLookup, "textLookup");
    }

    /** Result of applying the policy to a candidate list. */
    public record SuppressionResult(List<RankedResult> results, boolean suppressed, int droppedCount,
            boolean floored) {
        public SuppressionResult {
            results = List.copyOf(results == null ? List.of() : results);
        }

        /** Feature 295: back-compatible 3-arg constructor — {@code floored} defaults to {@code false}. */
        public SuppressionResult(List<RankedResult> results, boolean suppressed, int droppedCount) {
            this(results, suppressed, droppedCount, false);
        }
    }

    /**
     * Apply the policy (feature 295/296 back-compat overload — {@code recallFloor=false},
     * {@code roleDemote=false}).
     */
    public SuppressionResult apply(List<RankedResult> ranked, String query, boolean includeFuzzyMatches) {
        return apply(ranked, query, includeFuzzyMatches, false, false);
    }

    /**
     * Apply the policy (feature 296 back-compat overload — {@code roleDemote=false}).
     */
    public SuppressionResult apply(List<RankedResult> ranked, String query, boolean includeFuzzyMatches,
            boolean recallFloor) {
        return apply(ranked, query, includeFuzzyMatches, recallFloor, false);
    }

    /**
     * Apply the policy.
     *
     * @param ranked              the full ordered candidate list (already ranked by the search path)
     * @param query               the raw user query (for token extraction)
     * @param includeFuzzyMatches when true, return BM25 rows instead of suppressing (still capped)
     * @param recallFloor         when true, keep would-be-dropped rows capped to HEURISTIC if the drop
     *                            would empty the set (feature 295, main path only)
     * @param roleDemote          when true, sink {@code config.property role=message-bundle} rows below
     *                            higher-value co-matches and cap them to HEURISTIC (feature 296)
     */
    public SuppressionResult apply(List<RankedResult> ranked, String query, boolean includeFuzzyMatches,
            boolean recallFloor, boolean roleDemote) {
        SuppressionResult base = applyWithoutRoleDemote(ranked, query, includeFuzzyMatches, recallFloor);
        if (!roleDemote) {
            return base;
        }
        List<RankedResult> demoted = applyRoleDemotion(base.results());
        if (demoted == base.results()) {
            return base;
        }
        return new SuppressionResult(demoted, base.suppressed(), base.droppedCount(), base.floored());
    }

    private SuppressionResult applyWithoutRoleDemote(List<RankedResult> ranked, String query,
            boolean includeFuzzyMatches, boolean recallFloor) {
        List<RankedResult> input = ranked == null ? List.of() : ranked;
        if (input.isEmpty()) {
            return new SuppressionResult(input, false, 0, false);
        }
        // Feature 289 (FR-001/FR-001a/FR-005): the anchored-MIXED branch. An identity anchor
        // (EXACT/PROBE) confers set-wide TRUST (feature 144), but a co-existing BM25 row must not keep
        // reporting the matched artifact's intrinsic (often EXACT) confidence — that is the honesty hole
        // this feature closes. Re-band each above-HEURISTIC BM25 row to HEURISTIC, drop nothing
        // (recall-safe), preserve order, re-rank contiguously. includeFuzzyMatches does NOT weaken this
        // branch (FR-005) — it only affects the no-anchor drop path below. If no BM25 row actually needs
        // capping, return the ORIGINAL input UNCHANGED (byte-identical, FR-001a) — the overwhelmingly
        // common pure-EXACT-hit case never allocates a new list.
        if (hasIdentityAnchor(input)) {
            boolean needsCap = input.stream().anyMatch(row ->
                    row.matchPhase() == MatchPhase.BM25 && row.confidence().weight() > Confidence.HEURISTIC.weight());
            if (!needsCap) {
                return new SuppressionResult(input, false, 0, false);
            }
            List<RankedResult> reBanded = new ArrayList<>(input.size());
            for (RankedResult row : input) {
                RankedResult capped = row.matchPhase() == MatchPhase.BM25
                        && row.confidence().weight() > Confidence.HEURISTIC.weight()
                        ? row.withConfidence(Confidence.HEURISTIC)
                        : row;
                reBanded.add(capped.withRank(reBanded.size() + 1));
            }
            return new SuppressionResult(reBanded, false, 0, false);
        }
        // Feature 144 (FR-011/FR-002): trust-and-untouch the set ONLY when it carries a genuine IDENTITY
        // anchor (handled above). A set WITHOUT an identity anchor is processed over its BM25 SUBSET even
        // when deterministic CONTENT rows are present, so adding CONTENT rows never strips the HEURISTIC
        // cap / advisory from the genuine BM25 rows. Pre-144 (no CONTENT phase) this is byte-identical to
        // the old `!isAllBm25` gate, since a no-identity-anchor set is then necessarily all-BM25.
        Set<String> distinctiveTokens = distinctiveQueryTokens(query);
        Set<String> verbatimSupported = verbatimSupported(input, query, includeFuzzyMatches, distinctiveTokens);
        List<RankedResult> survivors = new ArrayList<>();
        List<RankedResult> droppedRows = new ArrayList<>();
        int dropped = 0;
        for (RankedResult row : input) {
            if (row.matchPhase() != MatchPhase.BM25) {
                // Feature 144: deterministic CONTENT (and any non-BM25) rows are never capped or
                // dropped — they carry genuine structured support. Re-ranked with the BM25 survivors
                // so ranks stay 1-based contiguous (determinism, FR-008).
                survivors.add(row.withRank(survivors.size() + 1));
                continue;
            }
            // Feature 137: suppress ONLY code-identifier kinds (US1); within those, require a DISTINCTIVE
            // token match (US2). includeFuzzyMatches and a null/non-code kind both keep the row without
            // calling hasQueryTokenSupport (the kind clause is the second operand by design).
            boolean keep = includeFuzzyMatches
                    || !isSuppressibleKind(row.kind())
                    || hasQueryTokenSupport(row, distinctiveTokens)
                    || verbatimSupported.contains(row.artifactId());
            if (keep) {
                survivors.add(row.withConfidence(Confidence.HEURISTIC).withRank(survivors.size() + 1));
            } else {
                dropped++;
                droppedRows.add(row);
            }
        }
        // Feature 295 (FR-005): when the drop would empty the set, optionally rebuild from dropped rows
        // capped to HEURISTIC — never widens a non-empty result (US3).
        if (recallFloor && survivors.isEmpty() && !droppedRows.isEmpty()) {
            List<RankedResult> floored = new ArrayList<>(droppedRows.size());
            for (RankedResult row : droppedRows) {
                floored.add(row.withConfidence(Confidence.HEURISTIC).withRank(floored.size() + 1));
            }
            return new SuppressionResult(floored, false, 0, true);
        }
        return new SuppressionResult(survivors, dropped > 0, dropped, false);
    }

    /**
     * Feature 472 (FR-003/FR-005a/FR-008): the ids of the rows the name test would drop that have a
     * composite query token verbatim in their literal content. One lookup per application, and none at all
     * when the query has no composite token or no row needs one. A failing lookup is no support, so
     * the policy then returns exactly what it returned before 472.
     */
    private Set<String> verbatimSupported(List<RankedResult> input, String query, boolean includeFuzzyMatches,
            Set<String> distinctiveTokens) {
        if (includeFuzzyMatches) {
            return Set.of();
        }
        List<String> tokens = VerbatimTokenSupport.compositeTokens(query);
        if (tokens.isEmpty()) {
            return Set.of();
        }
        Set<String> needText = new LinkedHashSet<>();
        for (RankedResult row : input) {
            if (row.matchPhase() == MatchPhase.BM25 && isSuppressibleKind(row.kind())
                    && !hasQueryTokenSupport(row, distinctiveTokens)) {
                needText.add(row.artifactId());
            }
        }
        if (needText.isEmpty()) {
            return Set.of();
        }
        Map<String, String> texts;
        try {
            texts = textLookup.literalTexts(List.copyOf(needText));
        } catch (RuntimeException unreadable) {
            return Set.of();
        }
        if (texts == null) {
            return Set.of();
        }
        List<Pattern> patterns = VerbatimTokenSupport.compileAll(tokens);
        Set<String> supported = new LinkedHashSet<>();
        for (String id : needText) {
            if (VerbatimTokenSupport.anyOccursVerbatim(texts.get(id), patterns)) {
                supported.add(id);
            }
        }
        return supported;
    }

    /**
     * Feature 296 (FR-005/FR-006): when a higher-value non-message-bundle row co-exists, stably sink
     * {@code config.property role=message-bundle} rows to the tail and cap them to HEURISTIC.
     */
    List<RankedResult> applyRoleDemotion(List<RankedResult> input) {
        if (input == null || input.isEmpty() || !hasHigherValueNonMessageBundle(input)) {
            return input;
        }
        List<RankedResult> nonMessageBundle = new ArrayList<>();
        List<RankedResult> messageBundle = new ArrayList<>();
        for (RankedResult row : input) {
            if (isMessageBundle(row)) {
                messageBundle.add(row.withConfidence(Confidence.HEURISTIC));
            } else {
                nonMessageBundle.add(row);
            }
        }
        List<RankedResult> merged = new ArrayList<>(nonMessageBundle.size() + messageBundle.size());
        merged.addAll(nonMessageBundle);
        merged.addAll(messageBundle);
        List<RankedResult> reranked = new ArrayList<>(merged.size());
        for (int index = 0; index < merged.size(); index++) {
            reranked.add(merged.get(index).withRank(index + 1));
        }
        return reranked;
    }

    /** Feature 296 (FR-007): a row is message-bundle iff kind=config.property and role=message-bundle. */
    static boolean isMessageBundle(RankedResult row) {
        return row != null
                && "config.property".equals(row.kind())
                && ConfigPropertyRoles.MESSAGE_BUNDLE.equals(row.role());
    }

    /**
     * Feature 296 (FR-005): true when any non-message-bundle row is an identity anchor or carries
     * confidence above HEURISTIC.
     */
    boolean hasHigherValueNonMessageBundle(List<RankedResult> ranked) {
        if (ranked == null) {
            return false;
        }
        for (RankedResult row : ranked) {
            if (isMessageBundle(row)) {
                continue;
            }
            if (row.matchPhase() == MatchPhase.EXACT || row.matchPhase() == MatchPhase.PROBE) {
                return true;
            }
            if (row.confidence().weight() > Confidence.HEURISTIC.weight()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Feature 144 (FR-011): true iff the set carries a genuine IDENTITY anchor — an {@code EXACT} or
     * {@code PROBE} (id/name) match. The suppression/advisory gate keys on this rather than "all BM25"
     * so a deterministic {@code CONTENT} row never confers set-wide trust on the lexical BM25 subset.
     */
    public boolean hasIdentityAnchor(List<RankedResult> ranked) {
        if (ranked == null) {
            return false;
        }
        return ranked.stream().anyMatch(row ->
                row.matchPhase() == MatchPhase.EXACT || row.matchPhase() == MatchPhase.PROBE);
    }

    /**
     * Feature 289 (FR-003): true iff the set carries any row MORE trustworthy than a lexical BM25
     * match — {@code EXACT}, {@code PROBE}, or the deterministic {@code CONTENT} phase. Names the
     * honesty concept "a more-trustworthy match co-exists" (FR-004). Deliberately NOT the MIXED-branch
     * gate: gating the no-drop re-band branch on this broader predicate would RESURRECT a BM25 row that
     * feature 144's no-anchor loop currently drops for a CONTENT-only + unsupported-BM25 set, which
     * would change membership (see spec Clarifications). The branch gate remains
     * {@link #hasIdentityAnchor} (EXACT/PROBE only); the CONTENT-only case is honoured by the
     * pre-existing no-anchor loop instead (FR-002/FR-004).
     */
    public boolean hasHigherConfidenceThanBm25(List<RankedResult> ranked) {
        if (ranked == null) {
            return false;
        }
        return ranked.stream().anyMatch(row -> row.matchPhase() == MatchPhase.EXACT
                || row.matchPhase() == MatchPhase.PROBE
                || row.matchPhase() == MatchPhase.CONTENT);
    }

    /**
     * True iff every row is a BM25-phase match. Retained as a public helper (no longer gates
     * {@link #apply}); the gate is {@link #hasIdentityAnchor}.
     */
    public boolean isAllBm25(List<RankedResult> ranked) {
        if (ranked == null || ranked.isEmpty()) {
            return false;
        }
        return ranked.stream().allMatch(row -> row.matchPhase() == MatchPhase.BM25);
    }

    /**
     * Significant query tokens = {@link CamelCaseTokenExpander#expandQuery(String)} constituents of
     * length &ge; 2 (each whitespace word split independently; no space-containing pseudo-token).
     */
    public Set<String> significantQueryTokens(String query) {
        return significantTokensOf(query);
    }

    private static Set<String> significantTokensOf(String query) {
        Set<String> tokens = new LinkedHashSet<>();
        for (String token : CamelCaseTokenExpander.expandQuery(query)) {
            if (token != null && token.length() >= 2) {
                tokens.add(token);
            }
        }
        return tokens;
    }

    /**
     * Feature 137 (US2): the significant query tokens that count as DISTINCTIVE support — significant
     * tokens minus the generic identifier-noise stop set. A row supported only by a generic split token is
     * therefore unsupported. Whole compound tokens (e.g. {@code savePatient}, {@code getName}) survive
     * because {@link CamelCaseTokenExpander#expandQuery} prepends the whole lowercased word.
     */
    public Set<String> distinctiveQueryTokens(String query) {
        return distinctiveTokensOf(query);
    }

    /** Feature 472: the same split without a policy instance, for callers that only tokenize. */
    public static Set<String> distinctiveTokensOf(String query) {
        Set<String> tokens = significantTokensOf(query);
        tokens.removeAll(GENERIC_TOKENS);
        return tokens;
    }

    /**
     * Feature 137 (US1): a kind is suppression-eligible iff it is a code-identifier kind (a
     * {@link #SUPPRESSIBLE_KIND_PREFIXES} prefix). A null/unknown kind is NON-suppressible (recall-safe;
     * production rows always carry a kind).
     */
    public static boolean isSuppressibleKind(String kind) {
        if (kind == null) {
            return false;
        }
        for (String prefix : SUPPRESSIBLE_KIND_PREFIXES) {
            if (kind.startsWith(prefix)) {
                return true;
            }
        }
        return false;
    }

    /**
     * A row is supported iff at least one significant query token equals (case-insensitive) a whole
     * identifier token of the row's {@code name} or {@code qualifiedName}. Whole-token equality
     * (NOT substring) is the discriminator the BM25 {@code searchableText} scatter match lacks.
     */
    public boolean hasQueryTokenSupport(RankedResult row, Set<String> queryTokens) {
        if (queryTokens.isEmpty() || row == null) {
            return false;
        }
        Set<String> nameTokens = new LinkedHashSet<>();
        nameTokens.addAll(CamelCaseTokenExpander.expandQuery(row.name()));
        nameTokens.addAll(CamelCaseTokenExpander.expandQuery(simpleQualifiedName(row.qualifiedName())));
        for (String token : queryTokens) {
            if (nameTokens.contains(token)) {
                return true;
            }
        }
        return false;
    }

    /**
     * The support-bearing identifier tokens of a qualified name: the SIMPLE declaring-type name plus
     * the member name, with the package and the parameter list excluded.
     *
     * <p>The parameter list is dropped FIRST — parameter types may themselves be fully qualified
     * (e.g. {@code com.acme.Foo#bar(org.openmrs.Patient)}), and a parameter's package segment must
     * never grant support (that would be corpus-dependent, FR-008). The declaring type is then
     * simplified to its last dotted segment so the package is excluded, and the member name is kept.
     */
    private static String simpleQualifiedName(String qualifiedName) {
        if (qualifiedName == null || qualifiedName.isBlank()) {
            return "";
        }
        String trimmed = qualifiedName.trim();
        // Drop the parameter list entirely — param types (possibly FQ) must not contribute support.
        int paren = trimmed.indexOf('(');
        if (paren >= 0) {
            trimmed = trimmed.substring(0, paren);
        }
        int hash = trimmed.indexOf('#');
        String typePart = hash >= 0 ? trimmed.substring(0, hash) : trimmed;
        String memberPart = hash >= 0 ? trimmed.substring(hash + 1) : "";
        return (lastDottedSegment(typePart) + " " + memberPart).trim();
    }

    private static String lastDottedSegment(String value) {
        int lastDot = value.lastIndexOf('.');
        return lastDot >= 0 ? value.substring(lastDot + 1) : value;
    }
}
