package io.effective.retrieval.core.runtime.claims;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.claims.ClaimReference;
import io.effective.retrieval.core.runtime.service.resolve.SymbolNameForm;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;

/**
 * Feature 321 (T023 / FR-017, research D1): resolve a claim reference to candidate artifacts, and
 * disclose what it found.
 *
 * <p>Indexes are built ONCE per snapshot and reused across a batch — a 50-claim call must not walk
 * 42,000 artifacts fifty times.
 *
 * <p><strong>The existential rule lives at the call sites, not here.</strong> This class only ever
 * reports what matched; it never picks. A predicate then evaluates across ALL candidates and may
 * only return a negative when every one of them disagrees. That split is deliberate: resolution
 * stays honest and auditable, and the "which candidate won" decision is visible in the result.
 */
public final class ClaimSubjectResolver {

    private final GraphSnapshot snapshot;
    private final Map<String, List<String>> byName = new LinkedHashMap<>();
    private final Map<String, List<String>> byQualifiedName = new LinkedHashMap<>();
    /** Feature 496 (plan D4): built on the first not-found claim of a batch, then reused; never for a clean batch. */
    private ClaimCandidates candidates;

    public ClaimSubjectResolver(GraphSnapshot snapshot) {
        this.snapshot = snapshot;
        if (snapshot == null) {
            return;
        }
        for (Artifact a : snapshot.artifacts()) {
            index(byName, a.name(), a.id());
            index(byQualifiedName, a.qualifiedName(), a.id());
        }
    }

    private static void index(Map<String, List<String>> map, String key, String id) {
        if (key == null || key.isBlank()) {
            return;
        }
        map.computeIfAbsent(key.toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(id);
    }

    /** True iff the snapshot is present but carries no artifacts (distinct from "no snapshot"). */
    public boolean isEmptyIndex() {
        return snapshot != null && !snapshot.artifacts().iterator().hasNext();
    }

    /**
     * Resolve one reference. Candidate ids are returned sorted so a batch is byte-identical across
     * runs regardless of insertion order (FR-025).
     */
    public Resolved resolve(ClaimReference reference) {
        if (snapshot == null) {
            return new Resolved(List.of(), ClaimReference.Resolution.UNRESOLVED);
        }
        String raw = reference.ref();
        String key = raw.toLowerCase(Locale.ROOT);

        List<String> ids = new ArrayList<>();
        ClaimReference.Resolution resolution;
        if (snapshot.artifact(raw).isPresent()) {
            ids.add(raw);
            resolution = ClaimReference.Resolution.EXACT;
        } else if (byQualifiedName.containsKey(key)) {
            ids.addAll(byQualifiedName.get(key));
            resolution = ids.size() == 1
                    ? ClaimReference.Resolution.EXACT : ClaimReference.Resolution.AMBIGUOUS;
        } else if (byName.containsKey(key)) {
            ids.addAll(byName.get(key));
            resolution = ids.size() == 1
                    ? ClaimReference.Resolution.INFERRED : ClaimReference.Resolution.AMBIGUOUS;
        } else {
            // FALLBACK: the member form (`Owner.member` / `Owner#member`), which is how an agent
            // actually names a method. See resolveMemberForm.
            List<String> members = resolveMemberForm(raw);
            if (members.isEmpty()) {
                return new Resolved(List.of(), ClaimReference.Resolution.UNRESOLVED);
            }
            ids.addAll(members);
            resolution = ids.size() == 1
                    ? ClaimReference.Resolution.INFERRED : ClaimReference.Resolution.AMBIGUOUS;
        }

        // The caller's OPTIONAL kind hint narrows. Note this is the hint on the REFERENCE, never the
        // kind a has-kind claim ASSERTS -- using the assertion to narrow its own subject would beg
        // the question.
        if (reference.kind() != null) {
            List<String> narrowed = new ArrayList<>();
            for (String id : ids) {
                if (snapshot.artifact(id).map(Artifact::kind).filter(reference.kind()::equals).isPresent()) {
                    narrowed.add(id);
                }
            }
            ids = narrowed;
            if (ids.isEmpty()) {
                return new Resolved(List.of(), ClaimReference.Resolution.UNRESOLVED);
            }
            resolution = ids.size() == 1
                    ? ClaimReference.Resolution.EXACT : ClaimReference.Resolution.AMBIGUOUS;
        }
        return new Resolved(List.copyOf(new TreeSet<>(ids)), resolution);
    }

    /**
     * Feature 321 (T040 fix) — resolve the MEMBER form, {@code Owner.member} or {@code Owner#member}.
     *
     * <p><strong>Why this rung exists.</strong> A method's {@code qualifiedName} carries its parameter
     * list — {@code org.openmrs.api.impl.PatientServiceImpl#savePatient(Patient)} — so a caller writing
     * {@code PatientServiceImpl.savePatient} matches neither the exact-QN rung (they do not write the
     * parameters) nor the simple-name rung (they do not write the bare member name). Without this the
     * engine answered {@code SUBJECT_NOT_FOUND} for a method that IS indexed, and which ER's own
     * {@code resolve_symbol} resolves UNIQUELY from the same string. That is the worst answer this
     * surface can give — decisive, actionable, and wrong — and it put two ER surfaces in disagreement
     * about one name. The corpus replay found it: 22 of 44 pinned claims were false not-founds.
     *
     * <p><strong>Why it reuses {@link SymbolNameForm} rather than parsing names again.</strong> That
     * classifier is feature 292's shipped, pure, plugin-agnostic name-form parser and is already what
     * {@code resolve_symbol} classifies with. A second name grammar beside it would be the "no second
     * X" duplication the constitution forbids, and the two would drift.
     *
     * <p>The owner is checked, not decorative: a member matches only when the owner part of its
     * qualified name equals the written type part or ends with {@code "." + typePart}. Otherwise
     * {@code Anything.savePatient} would resolve to every {@code savePatient} in the corpus.
     */
    private List<String> resolveMemberForm(String raw) {
        java.util.TreeSet<String> out = new java.util.TreeSet<>();
        for (SymbolNameForm.Interpretation form : SymbolNameForm.classify(raw)) {
            if (form.formKind() != SymbolNameForm.FormKind.MEMBER || form.typePart() == null) {
                continue;
            }
            String memberKey = form.simpleName().toLowerCase(Locale.ROOT);
            for (String id : byName.getOrDefault(memberKey, List.of())) {
                // Feature 456: a `Owner#name(params)` ref keeps only the overload with that stored spelling,
                // the same rule resolve_symbol applies, so a wrong signature stays UNRESOLVED.
                if (ownerMatches(id, form.typePart()) && (form.signature() == null || snapshot.artifact(id)
                        .map(a -> SymbolNameForm.signatureMatches(a.qualifiedName(), form.signature()))
                        .orElse(false))) {
                    out.add(id);
                }
            }
        }
        return List.copyOf(out);
    }

    /**
     * Feature 321 (final review, I3) — resolve a DOTTED token that is a suffix of an indexed type's
     * qualified name, i.e. a nested type written as {@code Outer.Inner}.
     *
     * <p>Source writes a nested type the same way it writes a qualified one, so {@code VisitDAO.Callback}
     * is dotted but not qualified. Callers that treat every dotted token as fully qualified refute true
     * claims about nested types. Matching on a dot boundary keeps {@code Foo.Bar} from matching
     * {@code XFoo.Bar}, and the caller decides what to do when several candidates match.
     */
    public List<String> resolveDottedTypeSuffix(String token) {
        int lastDot = token.lastIndexOf('.');
        if (lastDot < 0) {
            return List.of();
        }
        String tail = token.substring(lastDot + 1).toLowerCase(Locale.ROOT);
        java.util.TreeSet<String> out = new java.util.TreeSet<>();
        for (String id : byName.getOrDefault(tail, List.of())) {
            String qualifiedName = snapshot.artifact(id).map(Artifact::qualifiedName).orElse("");
            // Feature 514 (FR-002): the one predicate resolve_symbol's TYPE branch applies, so the two surfaces
            // name the same types for a dotted name. Same comparison as before (lowercased equality or "." suffix).
            if (SymbolNameForm.qualifiedNameMatches(qualifiedName, token)) {
                out.add(id);
            }
        }
        return List.copyOf(out);
    }

    /** True iff {@code id}'s qualified name is a member whose declaring type matches {@code typePart}. */
    private boolean ownerMatches(String id, String typePart) {
        String qualifiedName = snapshot.artifact(id).map(Artifact::qualifiedName).orElse("");
        int hash = qualifiedName.indexOf('#');
        if (hash < 0) {
            return false; // not a member qualified name at all
        }
        String owner = qualifiedName.substring(0, hash);
        return owner.equalsIgnoreCase(typePart)
                || owner.toLowerCase(Locale.ROOT).endsWith("." + typePart.toLowerCase(Locale.ROOT));
    }

    /**
     * Feature 496 (FR-007): the nearest-real-candidate index over this resolver's snapshot. A resolver serves one
     * batch on one thread (CheckFactsService), so the lazy build needs no lock.
     */
    ClaimCandidates candidates() {
        if (candidates == null) {
            candidates = new ClaimCandidates(snapshot);
        }
        return candidates;
    }

    /** What a reference matched, and how. */
    public record Resolved(List<String> candidateIds, ClaimReference.Resolution resolution) {

        public boolean isResolved() {
            return !candidateIds.isEmpty();
        }

        public int total() {
            return candidateIds.size();
        }

        /** Echo the disclosure onto the reference: resolution, candidate count, witnessing id. */
        public ClaimReference echo(ClaimReference reference, String witnessId) {
            return reference.resolvedAs(resolution, total(),
                    witnessId != null ? witnessId : (candidateIds.isEmpty() ? null : candidateIds.get(0)));
        }
    }
}
