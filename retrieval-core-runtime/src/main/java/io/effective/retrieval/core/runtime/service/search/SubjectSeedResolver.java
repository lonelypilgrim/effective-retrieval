package io.effective.retrieval.core.runtime.service.search;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolOutcome;
import io.effective.retrieval.core.runtime.service.resolve.ResolveSymbolRequest;
import io.effective.retrieval.core.runtime.service.resolve.ResolvedRef;
import io.effective.retrieval.core.runtime.service.resolve.SymbolNameForm;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Feature 299 — the subject resolver. A pure, deterministic (given a fixed snapshot) function that maps a
 * raw multi-word search query to the concrete artifacts it names, INDEPENDENT of BM25 rank, so a
 * lexically buried identifier still drives graph expansion.
 *
 * <p>Pipeline (research.md D5/D6): whitespace-split → shape gate (a token is subject-eligible iff it
 * contains an ASCII uppercase letter, {@code .}, or {@code #}; purely-lowercase / snake_case is rejected)
 * → classify ({@link SymbolNameForm#classify}) → resolve by exact name via the injected
 * {@link SymbolResolver} (bound to {@code RetrievalService.resolveSymbol}) → distinctiveness gate (accept
 * {@code UNIQUE}, or {@code CANDIDATES} with {@code size <= DISTINCTIVENESS_CAP} and
 * {@code omittedCount == 0} and not {@code truncated}) → aggregate cap ({@code AGGREGATE_SUBJECT_SEED_CAP}
 * total, ordered by resolution confidence desc then artifactId asc). Every shape-gated token that does not
 * become a seed is recorded as a structured {@link SubjectSeedSkip} (SC-003 auditing).
 *
 * <p>Never fabricates: a token that does not resolve distinctively seeds nothing (FR-005/FR-012).
 */
public final class SubjectSeedResolver {

    /** FR-005: a shape-gated token seeds only if it resolves UNIQUE, or to at most this many candidates. */
    public static final int DISTINCTIVENESS_CAP = 5;

    /** FR-006b: total priority subject seeds retained across all tokens in a single query. */
    public static final int AGGREGATE_SUBJECT_SEED_CAP = 5;

    /**
     * Aggregate-overflow selection order (FR-006b/TQ-008): resolution confidence (weight) desc, then
     * artifactId asc — deterministic and compile-safe against the real 292 {@link ResolvedRef} fields.
     */
    private static final Comparator<Accepted> AGGREGATE_ORDER =
            Comparator.comparingDouble((Accepted a) -> a.subject.confidence().weight()).reversed()
                    .thenComparing(a -> a.subject.artifactId());

    /** The name-resolution seam (bound to {@code RetrievalService.resolveSymbol} in production). */
    @FunctionalInterface
    public interface SymbolResolver {
        ResolveSymbolOutcome resolve(ResolveSymbolRequest request);
    }

    private final SymbolResolver resolver;

    public SubjectSeedResolver(SymbolResolver resolver) {
        this.resolver = Objects.requireNonNull(resolver, "resolver");
    }

    /** Resolve the subject seeds (and skip audit) for a raw query. Never null. */
    public SubjectSeedResult resolve(String query) {
        if (query == null || query.isBlank()) {
            return new SubjectSeedResult(List.of(), List.of());
        }
        List<Accepted> accepted = new ArrayList<>();
        List<SubjectSeedSkip> skips = new ArrayList<>();
        for (String token : query.trim().split("\\s+")) {
            if (token.isEmpty() || !shapeEligible(token)) {
                continue; // not a subject-shaped token — silently ignored (no skip record)
            }
            if (SymbolNameForm.classify(token).isEmpty()) {
                // Defensive: classify never returns empty for a non-blank token, but honour the contract.
                skips.add(new SubjectSeedSkip(token, SkipReason.UNRESOLVED));
                continue;
            }
            ResolveSymbolOutcome outcome = resolver.resolve(new ResolveSymbolRequest(token, null, null));
            switch (outcome.variant()) {
                case UNIQUE -> accepted.add(new Accepted(token, toSubject(outcome.unique(), Resolution.UNIQUE)));
                case CANDIDATES -> {
                    boolean distinctive = outcome.candidates().size() <= DISTINCTIVENESS_CAP
                            && outcome.omittedCount() == 0 && !outcome.truncated();
                    if (distinctive) {
                        for (ResolvedRef ref : outcome.candidates()) {
                            accepted.add(new Accepted(token, toSubject(ref, Resolution.CANDIDATES)));
                        }
                    } else {
                        skips.add(new SubjectSeedSkip(token, SkipReason.NON_DISTINCTIVE));
                    }
                }
                case NONE -> skips.add(new SubjectSeedSkip(token, SkipReason.UNRESOLVED));
            }
        }

        // Deterministic aggregate ordering, then dedup by artifactId (a subject named by two tokens must
        // not consume two cap slots), then the aggregate cap. Overflow ⇒ AGGREGATE_TRUNCATED skips.
        accepted.sort(AGGREGATE_ORDER);
        // Feature 402 (FR-004a): one id can be reached UNIQUE by one token and as a CANDIDATE by another;
        // the retained entry records the STRONGEST variant. Decided before dedup and without touching
        // AGGREGATE_ORDER, so retention and order are exactly what they were before 402.
        Set<String> uniqueIds = new LinkedHashSet<>();
        for (Accepted a : accepted) {
            if (a.subject.resolution() == Resolution.UNIQUE) {
                uniqueIds.add(a.subject.artifactId());
            }
        }
        List<ResolvedSubject> subjects = new ArrayList<>();
        Set<String> retainedIds = new LinkedHashSet<>();
        for (Accepted a : accepted) {
            if (retainedIds.contains(a.subject.artifactId())) {
                continue; // duplicate subject id already retained (or already dropped below) — skip quietly
            }
            if (subjects.size() < AGGREGATE_SUBJECT_SEED_CAP) {
                ResolvedSubject retained = uniqueIds.contains(a.subject.artifactId())
                        ? a.subject.withResolution(Resolution.UNIQUE) : a.subject;
                subjects.add(retained);
                retainedIds.add(a.subject.artifactId());
            } else {
                skips.add(new SubjectSeedSkip(a.tokenSurface, SkipReason.AGGREGATE_TRUNCATED));
            }
        }
        return new SubjectSeedResult(List.copyOf(subjects), List.copyOf(skips));
    }

    /** Shape gate (FR-004/D6): uppercase letter, {@code .}, or {@code #} ⇒ eligible. */
    static boolean shapeEligible(String token) {
        if (token.indexOf('.') >= 0 || token.indexOf('#') >= 0) {
            return true;
        }
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                return true;
            }
        }
        return false;
    }

    private static ResolvedSubject toSubject(ResolvedRef ref, Resolution resolution) {
        Confidence confidence = ref.confidence() == null ? Confidence.HEURISTIC : ref.confidence();
        return new ResolvedSubject(ref.artifactId(), ref.kind(), ref.name(), confidence, resolution);
    }

    /** A token-attributed accepted subject, retained until the aggregate cap is applied. */
    private static final class Accepted {
        private final String tokenSurface;
        private final ResolvedSubject subject;

        private Accepted(String tokenSurface, ResolvedSubject subject) {
            this.tokenSurface = tokenSurface;
            this.subject = subject;
        }
    }

    public enum SkipReason {
        /** Resolved to more than the distinctiveness cap, or a truncated/omitted candidate scan. */
        NON_DISTINCTIVE,
        /** Resolved to no artifact. */
        UNRESOLVED,
        /** Distinctive, but dropped because the aggregate seed cap was already full. */
        AGGREGATE_TRUNCATED
    }

    /**
     * Feature 402 (FR-004a): the resolve-outcome variant a subject was accepted under. {@code UNIQUE} is a
     * name that resolved to one artifact; {@code CANDIDATES} a name that resolved to 2..DISTINCTIVENESS_CAP
     * artifacts, every one of which is a subject. The anchor hint and the slice readout attribute a
     * promotion to one or the other.
     */
    public enum Resolution {
        UNIQUE, CANDIDATES
    }

    /** A resolved subject artifact (the priority-seed source). */
    public record ResolvedSubject(String artifactId, String kind, String name, Confidence confidence,
            Resolution resolution) {
        public ResolvedSubject {
            // A null resolution is a caller defect, not a default: silently reading it as UNIQUE would
            // mislabel the FR-004a attribution. The 4-arg constructor below is the explicit default.
            java.util.Objects.requireNonNull(resolution, "resolution");
        }

        /** Pre-402 shape: the resolution defaults to {@code UNIQUE} for the existing positional call sites. */
        public ResolvedSubject(String artifactId, String kind, String name, Confidence confidence) {
            this(artifactId, kind, name, confidence, Resolution.UNIQUE);
        }

        ResolvedSubject withResolution(Resolution newResolution) {
            return new ResolvedSubject(artifactId, kind, name, confidence, newResolution);
        }
    }

    /** A shape-gated token that did NOT become a seed, and why (SC-003 audit). */
    public record SubjectSeedSkip(String tokenSurface, SkipReason reason) {
    }

    /** The resolver output: the retained subjects (≤ aggregate cap) and the skip audit. */
    public record SubjectSeedResult(List<ResolvedSubject> subjects, List<SubjectSeedSkip> skips) {
        public SubjectSeedResult {
            subjects = List.copyOf(subjects == null ? List.of() : subjects);
            skips = List.copyOf(skips == null ? List.of() : skips);
        }

        public boolean hasSubjects() {
            return !subjects.isEmpty();
        }
    }
}
