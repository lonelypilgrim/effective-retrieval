package io.effective.retrieval.core.runtime.claims;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.claims.ClaimCandidate;
import io.effective.retrieval.core.api.model.claims.ClaimReference;
import io.effective.retrieval.core.api.model.claims.FactClaim;
import io.effective.retrieval.core.api.text.EditDistance;
import io.effective.retrieval.core.runtime.service.resolve.SymbolNameForm;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Feature 496 (FR-006..FR-008, plan D4): the real artifacts nearest to a reference that failed to resolve.
 *
 * <p>Computed over the SAME snapshot the verdict came from, so every candidate resolves in the generation that said
 * "not found". Plugin-agnostic by construction (Constitution I): it reads only {@code id}, {@code name},
 * {@code qualifiedName} and {@code kind}; membership is the {@code Owner#member} qualified-name rule the resolver
 * already uses; a kind hint is the caller's string compared for equality.
 *
 * <p><strong>The rule.</strong> When the reference is in member form and its owner text has at least one declared
 * member, the pool is that owner's members within two edits of the written member name, a member scored by the
 * nearer of its name and, for a signature-form {@code O#name(params)} qualified name, that {@code name} (so a wrong signature lists the real overloads at distance
 * 0, constructors spelled {@code <init>} included). Otherwise the pool is every artifact within two edits of the written simple
 * name. The pool is ordered by distance, then artifacts in the written qualifier, then artifacts of the hinted kind,
 * then name, then id, and the first three are served. Without a qualifier or a hint the order is exactly
 * {@code resolve_symbol}'s (feature 317).
 *
 * <p>Built at most once per batch, lazily, by {@link ClaimSubjectResolver#candidates()}: one pass over the
 * artifacts, then per claim a scan of the names within two of the written length.
 */
final class ClaimCandidates {

    private static final int MAX_DISTANCE = ClaimCandidate.MAX_DISTANCE;

    /** Distinct lowercase simple names, by length. */
    private final Map<Integer, List<String>> namesByLength = new HashMap<>();
    /** Lowercase simple name to the artifacts carrying it. */
    private final Map<String, List<Artifact>> byName = new HashMap<>();
    /** For member artifacts ({@code O#rest}): the last {@code .}-segment of {@code O}, lowercased, to the members. */
    private final Map<String, List<Artifact>> membersByOwnerTail = new HashMap<>();

    ClaimCandidates(GraphSnapshot snapshot) {
        if (snapshot == null) {
            return;
        }
        for (Artifact a : snapshot.artifacts()) {
            String name = a.name();
            if (name == null || name.isBlank()) {
                continue;
            }
            String key = name.toLowerCase(Locale.ROOT);
            List<Artifact> bucket = byName.get(key);
            if (bucket == null) {
                bucket = new ArrayList<>();
                byName.put(key, bucket);
                namesByLength.computeIfAbsent(key.length(), k -> new ArrayList<>()).add(key);
            }
            bucket.add(a);
            String owner = ownerOf(a.qualifiedName());
            if (owner != null) {
                membersByOwnerTail.computeIfAbsent(tail(owner), k -> new ArrayList<>()).add(a);
            }
        }
    }

    /** Up to three candidates for {@code ref}; empty when nothing lies within two edits. */
    List<ClaimCandidate> forRef(ClaimReference ref) {
        if (ref == null || byName.isEmpty()) {
            return List.of();
        }
        Written written = Written.parse(ref.ref(), this);
        if (written == null) {
            return List.of();
        }
        List<Scored> pool = new ArrayList<>();
        if (written.owner() != null) {
            for (Artifact a : membersOf(written.owner())) {
                score(a, written, ref.kind(), pool);
            }
        } else {
            int length = written.simple().length();
            for (int l = Math.max(0, length - MAX_DISTANCE); l <= length + MAX_DISTANCE; l++) {
                for (String name : namesByLength.getOrDefault(l, List.of())) {
                    if (EditDistance.osaWithin(name, written.simple(), MAX_DISTANCE) <= MAX_DISTANCE) {
                        for (Artifact a : byName.get(name)) {
                            score(a, written, ref.kind(), pool);
                        }
                    }
                }
            }
        }
        pool.sort(ORDER);
        List<ClaimCandidate> out = new ArrayList<>(FactClaim.MAX_CANDIDATES);
        for (int i = 0; i < pool.size() && out.size() < FactClaim.MAX_CANDIDATES; i++) {
            Artifact a = pool.get(i).artifact();
            out.add(new ClaimCandidate(a.id(), a.qualifiedName(), a.kind(), pool.get(i).distance()));
        }
        return List.copyOf(out);
    }

    /**
     * The written owner text when {@code ref} is a member form whose owner declares at least one indexed member
     * (FR-006), else empty. This is what lets a not-found {@code exists} say the owner was found.
     */
    Optional<String> declaringOwner(ClaimReference ref) {
        if (ref == null) {
            return Optional.empty();
        }
        Written written = Written.parse(ref.ref(), this);
        return written == null ? Optional.empty() : Optional.ofNullable(written.owner());
    }

    private void score(Artifact a, Written written, String kindHint, List<Scored> pool) {
        int distance = EditDistance.osaWithin(a.name().toLowerCase(Locale.ROOT), written.simple(), MAX_DISTANCE);
        if (written.owner() != null && distance > 0) {
            // Rule 1: a signature-form member is also scored by its qualified-name member segment, the spelling a
            // member-form reference uses. They differ where a plugin names a member apart from its qualified name,
            // e.g. a constructor `Owner#<init>(..)` named `Owner` (T030 SC-002 finding).
            String segment = memberSegment(a.qualifiedName());
            if (segment != null) {
                distance = Math.min(distance,
                        EditDistance.osaWithin(segment.toLowerCase(Locale.ROOT), written.simple(), MAX_DISTANCE));
            }
        }
        if (distance > MAX_DISTANCE) {
            return;
        }
        boolean qualifier = written.qualifier() != null && qualifierMatches(qualifierOf(a.qualifiedName()),
                written.qualifier());
        boolean kind = kindHint != null && kindHint.equals(a.kind());
        pool.add(new Scored(a, distance, qualifier ? 0 : 1, kind ? 0 : 1));
    }

    private List<Artifact> membersOf(String ownerText) {
        List<Artifact> out = new ArrayList<>();
        for (Artifact a : membersByOwnerTail.getOrDefault(tail(ownerText), List.of())) {
            if (ownerMatches(ownerOf(a.qualifiedName()), ownerText)) {
                out.add(a);
            }
        }
        return out;
    }

    private boolean hasMembers(String ownerText) {
        for (Artifact a : membersByOwnerTail.getOrDefault(tail(ownerText), List.of())) {
            if (ownerMatches(ownerOf(a.qualifiedName()), ownerText)) {
                return true;
            }
        }
        return false;
    }

    /**
     * An artifact's qualifier (spec gate r2): the text before the first {@code #} for a member, so a dotted
     * parameter list never moves it; otherwise the text before the last {@code .}; otherwise none.
     */
    static String qualifierOf(String qualifiedName) {
        if (qualifiedName == null) {
            return null;
        }
        String owner = ownerOf(qualifiedName);
        if (owner != null) {
            return owner;
        }
        int dot = qualifiedName.lastIndexOf('.');
        return dot > 0 ? qualifiedName.substring(0, dot) : null;
    }

    /** The owner text {@code O} of a member qualified name {@code O#rest}, or null. */
    private static String ownerOf(String qualifiedName) {
        if (qualifiedName == null) {
            return null;
        }
        int hash = qualifiedName.indexOf('#');
        return hash > 0 ? qualifiedName.substring(0, hash) : null;
    }

    /**
     * The member name of a signature-form qualified name {@code O#name(params)}, by {@link SymbolNameForm}'s one
     * signature rule (exactly one {@code (} after a non-empty name, one {@code )}, as the last character), or null.
     * Anything else lends no segment, so a row that merely embeds a member's text ({@code <kind>:O#m(..):<rule>}) is
     * scored by its name alone (T030 run 2).
     */
    private static String memberSegment(String qualifiedName) {
        int hash = qualifiedName == null ? -1 : qualifiedName.indexOf('#');
        return hash < 0 ? null : SymbolNameForm.signatureName(qualifiedName.substring(hash + 1).trim());
    }

    /** {@code ClaimSubjectResolver.ownerMatches}'s rule: equal, or a dot-boundary suffix, case-insensitively. */
    private static boolean ownerMatches(String owner, String written) {
        return owner != null && qualifierMatches(owner, written);
    }

    private static boolean qualifierMatches(String qualifier, String written) {
        if (qualifier == null) {
            return false;
        }
        String q = qualifier.toLowerCase(Locale.ROOT);
        String w = written.toLowerCase(Locale.ROOT);
        return q.equals(w) || q.endsWith("." + w);
    }

    private static String tail(String text) {
        return text.substring(text.lastIndexOf('.') + 1).toLowerCase(Locale.ROOT);
    }

    private record Scored(Artifact artifact, int distance, int qualifierTier, int kindTier) {
    }

    /** FR-008's total order: distance, qualifier match, kind-hint match, name (case-insensitive), id. */
    private static final Comparator<Scored> ORDER = Comparator.comparingInt(Scored::distance)
            .thenComparingInt(Scored::qualifierTier)
            .thenComparingInt(Scored::kindTier)
            .thenComparing(s -> s.artifact().name().toLowerCase(Locale.ROOT))
            .thenComparing(s -> s.artifact().id());

    /**
     * A written reference, parsed once. {@code simple} is lowercased; {@code owner} is set only when a member
     * interpretation's owner declares members (rule 1); {@code qualifier} is the type part of the first member
     * interpretation, else the text before the last {@code .}, else null.
     */
    private record Written(String simple, String qualifier, String owner) {

        static Written parse(String raw, ClaimCandidates index) {
            List<SymbolNameForm.Interpretation> forms = SymbolNameForm.classify(raw);
            if (forms.isEmpty()) {
                return null;
            }
            String simple = forms.getFirst().simpleName();
            String qualifier = null;
            String owner = null;
            for (SymbolNameForm.Interpretation f : forms) {
                if (f.formKind() != SymbolNameForm.FormKind.MEMBER || f.typePart() == null) {
                    continue;
                }
                if (qualifier == null) {
                    qualifier = f.typePart();
                }
                if (owner == null && index.hasMembers(f.typePart())) {
                    owner = f.typePart();
                    simple = f.simpleName();
                }
            }
            String trimmed = raw.trim();
            if (qualifier == null && trimmed.indexOf('#') < 0 && trimmed.lastIndexOf('.') > 0) {
                qualifier = trimmed.substring(0, trimmed.lastIndexOf('.'));
            }
            return new Written(simple.toLowerCase(Locale.ROOT), qualifier, owner);
        }
    }
}
