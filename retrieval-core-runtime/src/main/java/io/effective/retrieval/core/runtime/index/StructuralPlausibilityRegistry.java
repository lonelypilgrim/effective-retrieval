package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.IndexDiagnosticCodes;
import io.effective.retrieval.core.api.model.StructuralPlausibilityRule;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Feature 337 (FR-001/FR-001a) — the plugin-contributed structural-plausibility registry.
 *
 * <p>Built ONCE from the live {@link RetrievalPlugin} list's {@code structuralPlausibilityRules()}
 * declarations on the real boot path ({@code RetrievalRuntimeFactory}), it answers one question about a
 * persisted {@link IndexingManifest}: does its shape look like a generation that lost a whole edge
 * family? The motivating shape is {@code alfresco-community-repo} at 119,176 links with ZERO
 * {@code calls} edges while thousands of {@code java.method} artifacts remained — a state features 332
 * and 333 each closed a mechanism for, and which nothing then refused to serve.
 *
 * <p><strong>Core knows no plugin semantics.</strong> This class never mentions {@code java.method} or
 * {@code calls}; it evaluates whatever triples the loaded plugins declared. Mirrors
 * {@code EntrypointKindRegistry} (feature 249), which removed the same Principle I coupling for
 * entrypoint kinds, including its no-core-seeded-defaults rule: <strong>there is deliberately no
 * built-in rule.</strong> A registry built from a plugin set that declares nothing reports EVERY
 * generation clean. That is a real false-green risk, which is why the owning plugin's declaration is
 * asserted directly by {@code StructuralPlausibilityDeclarationTest} rather than assumed to exist.
 *
 * <p><strong>A clean verdict is "no recorded gap", never "complete".</strong> The predicate is a
 * heuristic with deliberately narrow reach: it cannot see partial edge loss (any non-zero count is
 * clean), a wipe on a corpus below the declared threshold, or a snapshot-only prune while the generated
 * count stayed positive. Those limits are stated in the spec (SC-006) rather than hidden.
 *
 * <p>Rules are held in declaration order, sorted for determinism across JVMs (the 173 hash-seed lesson
 * that {@code EntrypointKindRegistry} also encodes). Duplicate identical declarations are permitted;
 * unlike the entrypoint registry there is no conflict case to reject, because two plugins declaring
 * different thresholds for the same kind are both simply evaluated — a firing rule is a disjunction, so
 * the stricter one wins naturally.
 */
public final class StructuralPlausibilityRegistry {

    private final List<StructuralPlausibilityRule> rules;

    private StructuralPlausibilityRegistry(List<StructuralPlausibilityRule> rules) {
        this.rules = rules;
    }

    /** Build from all loaded plugins' declarations. Deterministic; never null. */
    public static StructuralPlausibilityRegistry build(List<RetrievalPlugin> plugins) {
        List<StructuralPlausibilityRule> collected = new ArrayList<>();
        for (RetrievalPlugin plugin : plugins == null ? List.<RetrievalPlugin>of() : plugins) {
            List<StructuralPlausibilityRule> declared = plugin.structuralPlausibilityRules();
            if (declared == null) {
                continue;
            }
            for (StructuralPlausibilityRule rule : declared) {
                if (rule != null && !collected.contains(rule)) {
                    collected.add(rule);
                }
            }
        }
        // Sorted, not hash-ordered: the fired rule is named in a user-visible diagnostic, so which rule
        // wins a multi-rule tie must not vary between JVMs.
        collected.sort(Comparator.comparing(StructuralPlausibilityRule::kind)
                .thenComparing(StructuralPlausibilityRule::requiredLinkType)
                .thenComparingInt(StructuralPlausibilityRule::minKindCount));
        return new StructuralPlausibilityRegistry(List.copyOf(collected));
    }

    /** A registry with no rules — every generation evaluates clean. For tests and unwired paths. */
    public static StructuralPlausibilityRegistry empty() {
        return new StructuralPlausibilityRegistry(List.of());
    }

    /** The declared rules, in deterministic order. */
    public List<StructuralPlausibilityRule> rules() {
        return rules;
    }

    /**
     * Evaluate the persisted counts. Reads the GENERATED {@code kindCounts}/{@code linkTypeCounts}
     * (feature 112: {@code linkCount} is producer-emitted, {@code graphLinkCount} is post-dedup/prune),
     * so a snapshot that pruned every edge of a type while the generated count stayed positive does NOT
     * fire — a stated limit, not an oversight.
     */
    public Verdict evaluate(IndexingManifest manifest) {
        if (manifest == null) {
            return Verdict.clean();
        }
        Map<String, Integer> kindCounts = manifest.kindCounts();
        Map<String, Integer> linkTypeCounts = manifest.linkTypeCounts();
        for (StructuralPlausibilityRule rule : rules) {
            int observedKindCount = kindCounts.getOrDefault(rule.kind(), 0);
            // A manifest written before a link type existed has no key for it; absent and explicitly
            // zero are the same claim here ("this generation carries none of these edges").
            int observedLinkCount = linkTypeCounts.getOrDefault(rule.requiredLinkType(), 0);
            if (observedKindCount >= rule.minKindCount() && observedLinkCount == 0) {
                return new Verdict(true, rule, observedKindCount);
            }
        }
        return Verdict.clean();
    }

    /**
     * Feature 337 (FR-002) — the {@code index.implausible_histogram} diagnostic for a manifest, or empty
     * when the manifest evaluates clean.
     *
     * <p>Built here rather than at the call site so the serving path gains only a handful of lines:
     * {@code RetrievalService.java} sits at an exact-equality hot-class pin, and the diagnostic's four
     * structured details plus its wording are this class's concern anyway.
     *
     * <p>The message deliberately says <em>"no {@code X} links were recorded"</em> and names the verdict a
     * heuristic. It must never claim the graph is incomplete as a proven fact, and its ABSENCE must never
     * be rendered as completeness.
     */
    public java.util.Optional<Diagnostic> implausibilityDiagnostic(IndexingManifest manifest) {
        Verdict verdict = evaluate(manifest);
        if (!verdict.implausible()) {
            return java.util.Optional.empty();
        }
        StructuralPlausibilityRule rule = verdict.firedRule();
        return java.util.Optional.of(new Diagnostic(
                IndexDiagnosticCodes.IMPLAUSIBLE_HISTOGRAM,
                DiagnosticSeverity.WARN,
                "This generation holds " + verdict.observedKindCount() + " " + rule.kind()
                        + " artifacts but recorded zero " + rule.requiredLinkType() + " links. That "
                        + "combination is implausible and usually means the generation lost that edge "
                        + "family; treat it as untrustworthy for any claim that something is absent.",
                List.of(), null, List.of(),
                "Re-index the project (index --force) and compare the " + rule.requiredLinkType()
                        + " count. This verdict is a heuristic over persisted counts, not proof of loss.",
                manifest.generationId(), "core-runtime",
                Map.of(IndexDiagnosticCodes.IMPLAUSIBLE_DETAIL_KIND, rule.kind(),
                        IndexDiagnosticCodes.IMPLAUSIBLE_DETAIL_KIND_COUNT, verdict.observedKindCount(),
                        IndexDiagnosticCodes.IMPLAUSIBLE_DETAIL_LINK_TYPE, rule.requiredLinkType(),
                        IndexDiagnosticCodes.IMPLAUSIBLE_DETAIL_LINK_COUNT, 0)));
    }

    /**
     * Feature 337 (FR-003) — does this status carry the implausibility verdict?
     *
     * <p>The four constrained read surfaces key their absence-as-fact suppression off THIS, not off
     * {@code freshness == "PARTIAL"}. The distinction is load-bearing: {@code PARTIAL} is also produced
     * by generation drift, a missing Lucene generation, and missing index pieces, none of which imply
     * anything about graph shape. Suppressing honest zeros on those would make the tools less useful
     * for no honesty gain — and it is the one wrong implementation this design rules out, pinned by
     * {@code NegativeClaimSuppressionTest#driftAloneKeepsTheHonestZero}.
     *
     * <p>Static and diagnostic-based rather than a threaded verdict object: every one of the four read
     * models already holds the status, so this needs no new plumbing through four callback seams.
     */
    public static boolean implausible(List<Diagnostic> statusDiagnostics) {
        if (statusDiagnostics == null) {
            return false;
        }
        return statusDiagnostics.stream()
                .anyMatch(d -> d != null && IndexDiagnosticCodes.IMPLAUSIBLE_HISTOGRAM.equals(d.code()));
    }

    /**
     * Feature 345 (FR-033) — the widened 337 code set: this status makes an ABSENCE claim untrustworthy.
     *
     * <p>{@code {index.implausible_histogram, index.coverage_violation}}. This is the ONE predicate with
     * negative-claim-suppression semantics, and it is what the four constrained read surfaces key off.
     * The surface SET is unchanged; only the code set widens.
     *
     * <p>Two codes are deliberately OUTSIDE it, and the exclusions are the load-bearing part:
     *
     * <ul>
     *   <li>{@code index.coverage_empty_extractor} (WARN) fires on nearly every healthy corpus — six of
     *       sixteen domain-declaring default extractors hit it on a healthy tree — so registering it
     *       would strip these surfaces from almost everything.</li>
     *   <li>{@code index.census_missing} reports a missing evidence base, which the {@code INVALID}
     *       aggregate and the {@code UNKNOWN} completeness already carry. Widening suppression on a
     *       corruption path is an unmeasured change to a surface set FR-033 forbids widening.</li>
     * </ul>
     *
     * <p>Do NOT collapse this with {@link #demotesToInvalid(List)}: they answer different questions and
     * disagree about {@code index.census_missing} on purpose.
     */
    public static boolean absenceUnreliable(List<Diagnostic> statusDiagnostics) {
        return anyCode(statusDiagnostics, ABSENCE_UNRELIABLE_CODES);
    }

    /**
     * Feature 345 (FR-033) — {@link #absenceUnreliable(List)} over a list of CODES.
     *
     * <p>Both shapes exist because {@code ExplainRelatedFormatter} tests a {@code List<String>} of codes
     * and never calls the {@code List<Diagnostic>} predicate at all: a {@code List<Diagnostic>}-only
     * widening would leave that surface behind while every other test passed.
     */
    public static boolean absenceUnreliableByCode(List<String> diagnosticCodes) {
        return anyOf(diagnosticCodes, ABSENCE_UNRELIABLE_CODES);
    }

    /**
     * Feature 345 — every code that demotes the aggregate to {@code INVALID}:
     * {@code {index.coverage_violation, index.census_missing}}.
     *
     * <p><strong>Not a suppression predicate</strong> and NOT registered with 337. It exists solely so
     * the {@code traverse} read-through admission and its degraded-load catch can recognise an INVALID
     * generation — including the FR-037 one that {@link #absenceUnreliable(List)} deliberately excludes.
     * Without it, a marker-present / census-absent generation still satisfies the "not FRESH, not
     * drifted, not implausible" early return and traverse publishes {@code retrieval.stale_generation}
     * for a generation that is not stale.
     *
     * <p>Named for what it does rather than for suppression precisely so a later reader does not
     * "simplify" it into the absence set. Admission, degrade and carriage — nothing else.
     */
    public static boolean demotesToInvalid(List<Diagnostic> statusDiagnostics) {
        return anyCode(statusDiagnostics, INVALID_DEMOTER_CODES);
    }

    /** Feature 345 — {@link #demotesToInvalid(List)} over a list of CODES. */
    public static boolean demotesToInvalidByCode(List<String> diagnosticCodes) {
        return anyOf(diagnosticCodes, INVALID_DEMOTER_CODES);
    }

    /**
     * Feature 345 — the absence-unreliable diagnostics actually PRESENT on a status.
     *
     * <p>A projection of {@link #absenceUnreliable(List)}, not a fourth predicate. It exists so the four
     * constrained read surfaces can COPY the reasons onto their own response without each one restating
     * the code set: three of them already did that for 337's single code, and three literal copies of a
     * two-code set is precisely how the sets drift apart.
     */
    public static List<Diagnostic> absenceUnreliableIn(List<Diagnostic> statusDiagnostics) {
        return statusDiagnostics == null ? List.of()
                : statusDiagnostics.stream()
                        .filter(d -> d != null && ABSENCE_UNRELIABLE_CODES.contains(d.code()))
                        .toList();
    }

    /**
     * Feature 345 (final review round 3, C1) — the SUPPRESSION MESSAGE for a status, built from the
     * diagnostics actually present rather than from a sentence written for one of them.
     *
     * <p>What this replaces was a hard-coded string chosen by {@code diagnostics.contains(
     * COVERAGE_VIOLATION)}. One code carries TWO facts — FR-014 ("an extractor's run failed") and FR-015
     * ("the generation published nothing at all") — and the sentence was written for FR-015 and emitted
     * verbatim for FR-014. FR-014 is the shape that reproduces in the wild (a corpus with 302 324
     * artifacts at 80 % completeness), so the surface an agent reads was publishing a confident false
     * statement about the index, in the feature whose thesis is that the system must stop doing that.
     * A code is not a fact; the {@link Diagnostic} is, and it already states its own kind and — for the
     * coverage verdict — its census figure, which is what discharges FR-033's "the suppression message
     * MUST carry the census figure" on the two surfaces whose diagnostic carrier is a list of CODES.
     *
     * <p>Both reasons are stated when both hold: they are independent facts about the generation, and
     * dropping one to keep the message short is the masking SC-009 exists to detect.
     *
     * @param statusDiagnostics the SERVED status diagnostics (never a result's code list — a code
     *                          carries no message and no figure)
     * @param emptyResultClause the surface's own closing sentence, e.g. what "empty" would have meant
     * @return the message, or {@code null} when no absence-unreliable diagnostic is present — the caller
     *         then has nothing to say and must fall back rather than invent a reason
     */
    public static String absenceUnreliableMessage(List<Diagnostic> statusDiagnostics,
            String emptyResultClause) {
        StringBuilder out = new StringBuilder();
        for (Diagnostic reason : absenceUnreliableIn(statusDiagnostics)) {
            if (reason.message() != null && !reason.message().isBlank()) {
                out.append(reason.message().trim()).append(' ');
            }
        }
        if (out.isEmpty()) {
            return null;
        }
        return out.append(emptyResultClause).toString();
    }

    /**
     * Feature 345 — the INVALID-demoter CODES present on a status, in status order and de-duplicated.
     *
     * <p>A projection of {@link #demotesToInvalid(List)}. {@code traverse} carries these onto its result
     * so an empty path list states the reason it cannot be read as graph absence. Carriage is not
     * registration: {@code index.census_missing} appears here and never in
     * {@link #absenceUnreliable(List)}.
     */
    public static List<String> demoterCodesIn(List<Diagnostic> statusDiagnostics) {
        return statusDiagnostics == null ? List.of()
                : statusDiagnostics.stream()
                        .filter(d -> d != null && INVALID_DEMOTER_CODES.contains(d.code()))
                        .map(Diagnostic::code)
                        .distinct()
                        .toList();
    }

    private static final java.util.Set<String> ABSENCE_UNRELIABLE_CODES = java.util.Set.of(
            IndexDiagnosticCodes.IMPLAUSIBLE_HISTOGRAM, IndexDiagnosticCodes.COVERAGE_VIOLATION);

    private static final java.util.Set<String> INVALID_DEMOTER_CODES = java.util.Set.of(
            IndexDiagnosticCodes.COVERAGE_VIOLATION, IndexDiagnosticCodes.CENSUS_MISSING);

    private static boolean anyCode(List<Diagnostic> diagnostics, java.util.Set<String> codes) {
        return diagnostics != null
                && diagnostics.stream().anyMatch(d -> d != null && codes.contains(d.code()));
    }

    private static boolean anyOf(List<String> diagnosticCodes, java.util.Set<String> codes) {
        return diagnosticCodes != null && diagnosticCodes.stream().anyMatch(codes::contains);
    }

    /**
     * The outcome of evaluating a manifest.
     *
     * <p>{@code observedKindCount} carries the count that actually satisfied the threshold, so the
     * diagnostic can name a real number instead of restating the threshold back at the reader.
     *
     * @param implausible true iff some rule fired
     * @param firedRule the first rule that fired in registry order, or {@code null} when clean
     * @param observedKindCount the observed kind count that satisfied the rule, or 0 when clean
     */
    public record Verdict(boolean implausible, StructuralPlausibilityRule firedRule, int observedKindCount) {

        static Verdict clean() {
            return new Verdict(false, null, 0);
        }
    }
}
