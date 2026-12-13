package io.effective.retrieval.index.lucene;

import java.util.Locale;

/**
 * Feature 119 — the PURE, deterministic field-aware ladder scorer for the ≥2-token structural probe.
 *
 * <p>A type+member query (e.g. {@code "PatientServiceImpl savePatient"}) is scored by <b>where</b> each
 * token matched. The leading/type token is laddered against the candidate's parsed <b>simple type
 * name</b>; the member token is laddered against the candidate's normalized {@code name}. Both ladders
 * are graded {@code EXACT > PREFIX > CONTAINS}. The combined outcome is a single score with
 * <b>non-overlapping bands</b> so a real type match can never tie or be outranked by an incidental
 * camelCase-split name match (the rank-4 defect this feature fixes).
 *
 * <p><b>No Lucene, no IO, no state.</b> The score is a pure function of the supplied field strings, so
 * it is fully unit-testable and insertion-order-independent. All bands sit strictly below the
 * exact-name probe value ({@code 1.0}) so the ladder never outranks the exact tiers (FR-005), and
 * strictly above the default {@code minScore} (0.25) — even after test-deranking (×0.7) — so lowering
 * the prior flat {@code 0.9} causes no recall loss at defaults (FR-006/D9).
 *
 * <p>The simple-type parse is <b>generic over the id shape</b> (no {@code java.*} kind is
 * special-cased): for a member id {@code …SimpleType#member(…)} it is the segment before {@code #};
 * for a type id with no {@code #} (e.g. {@code java.class:com.example.OrderService}) it is the segment
 * after the last package separator. The indexer joins nested types with {@code .}; {@code $} is
 * retained only defensively for foreign ids.
 */
final class MemberQueryRanker {

    enum TypeTier {
        EXACT, PREFIX, CONTAINS, SUBSTRING_FALLBACK, SPLIT_ONLY
    }

    enum MemberTier {
        EXACT, PREFIX, CONTAINS, NONE
    }

    /** Type-tier band bases, indexed by {@link TypeTier#ordinal()}. Gap of 0.07 between tiers. */
    private static final double[] TYPE_BASE = {0.95, 0.85, 0.75, 0.65, 0.55};

    /** Member sub-tier offset within a type band, indexed by {@link MemberTier#ordinal()}. Max 0.03. */
    private static final double[] MEMBER_OFFSET = {0.030, 0.020, 0.010, 0.000};

    private MemberQueryRanker() {
    }

    /** The leading/type token and the member token derived from a ≥2-token query (already normalized). */
    record MemberQuery(String typeToken, String memberToken) {
    }

    /** One probe candidate, built from already-read stored Lucene fields (all normalized except path). */
    record MemberCandidate(String artifactId, String nameNormalized, String simpleType,
                           String qualifiedNameNormalized, String idNormalized, String sourceLocation) {

        /** Build from the stored normalized fields, parsing the simple type from qn (fallback id). */
        static MemberCandidate from(String artifactId, String idNormalized, String nameNormalized,
                                    String qualifiedNameNormalized, String sourceLocation) {
            return new MemberCandidate(artifactId, safe(nameNormalized),
                    MemberQueryRanker.simpleType(qualifiedNameNormalized, idNormalized),
                    safe(qualifiedNameNormalized), safe(idNormalized), safe(sourceLocation));
        }
    }

    /** Ladder output: the banded score plus the winning tiers and a human/agent explanation. */
    record MemberRankScore(double score, TypeTier typeTier, MemberTier memberTier, String explanation) {
    }

    /**
     * Parse the candidate's simple type name from the qualified name (preferred) or id (fallback),
     * generically over the id shape. Returns "" only for a blank input.
     */
    static String simpleType(String qualifiedNameNormalized, String idNormalized) {
        String base = qualifiedNameNormalized != null && !qualifiedNameNormalized.isBlank()
                ? qualifiedNameNormalized
                : stripKindPrefix(idNormalized);
        if (base == null || base.isBlank()) {
            return "";
        }
        int hash = base.indexOf('#');
        String typePart = hash >= 0 ? base.substring(0, hash) : base;
        int sep = Math.max(typePart.lastIndexOf('.'), typePart.lastIndexOf('$'));
        String simple = sep >= 0 ? typePart.substring(sep + 1) : typePart;
        return simple.toLowerCase(Locale.ROOT);
    }

    /** Drop the {@code kind:} id prefix (kinds may contain dots, so cut at the FIRST colon). */
    private static String stripKindPrefix(String idNormalized) {
        if (idNormalized == null) {
            return "";
        }
        int colon = idNormalized.indexOf(':');
        return colon >= 0 ? idNormalized.substring(colon + 1) : idNormalized;
    }

    /** Score one candidate against the query. Pure and deterministic. */
    static MemberRankScore score(MemberQuery query, MemberCandidate candidate) {
        TypeTier typeTier = typeTier(query.typeToken(), candidate);
        MemberTier memberTier = memberTier(query.memberToken(), candidate.nameNormalized());
        double score = TYPE_BASE[typeTier.ordinal()] + MEMBER_OFFSET[memberTier.ordinal()];
        String explanation = "Multi-token field-aware probe: type "
                + typeTier + " (simpleType '" + candidate.simpleType() + "'), member "
                + memberTier + " (name '" + candidate.nameNormalized() + "')";
        return new MemberRankScore(score, typeTier, memberTier, explanation);
    }

    private static TypeTier typeTier(String typeToken, MemberCandidate candidate) {
        // Compare on a separator-insensitive canonical form so camelCase, snake_case, kebab-case,
        // and dotted spellings of the same type collapse (e.g. patient_service_impl ≡
        // PatientServiceImpl ≡ patientserviceimpl).
        String tt = canonical(typeToken);
        String simple = canonical(candidate.simpleType());
        if (!tt.isEmpty() && !simple.isEmpty()) {
            if (simple.equals(tt)) {
                return TypeTier.EXACT;
            }
            if (simple.startsWith(tt)) {
                return TypeTier.PREFIX;
            }
            if (simple.contains(tt)) {
                return TypeTier.CONTAINS;
            }
        }
        if (!tt.isEmpty()
                && (canonical(candidate.qualifiedNameNormalized()).contains(tt)
                || canonical(candidate.idNormalized()).contains(tt)
                || canonical(candidate.sourceLocation()).contains(tt))) {
            return TypeTier.SUBSTRING_FALLBACK;
        }
        return TypeTier.SPLIT_ONLY;
    }

    private static MemberTier memberTier(String memberToken, String nameNormalized) {
        String mt = canonical(memberToken);
        String name = canonical(nameNormalized);
        if (mt.isEmpty() || name.isEmpty()) {
            return MemberTier.NONE;
        }
        if (name.equals(mt)) {
            return MemberTier.EXACT;
        }
        if (name.startsWith(mt)) {
            return MemberTier.PREFIX;
        }
        if (name.contains(mt)) {
            return MemberTier.CONTAINS;
        }
        return MemberTier.NONE;
    }

    /** Lowercase, letters-and-digits only — collapses separators across naming conventions. */
    private static String canonical(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        StringBuilder builder = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (Character.isLetterOrDigit(ch)) {
                builder.append(Character.toLowerCase(ch));
            }
        }
        return builder.toString();
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }
}
