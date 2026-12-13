package io.effective.retrieval.core.runtime.review;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.claims.ClaimPredicate;
import io.effective.retrieval.core.api.model.claims.ClaimReference;
import io.effective.retrieval.core.api.model.claims.ClaimResult;
import io.effective.retrieval.core.api.model.claims.FactClaim;
import io.effective.retrieval.core.api.model.review.ClaimCheck;
import io.effective.retrieval.core.api.model.review.ClaimInput;
import io.effective.retrieval.core.api.model.review.ClaimType;
import io.effective.retrieval.core.api.model.review.ClaimVerdict;
import io.effective.retrieval.core.api.model.review.ReviewFragment;
import io.effective.retrieval.core.api.model.review.ReviewTarget;
import io.effective.retrieval.core.api.model.review.TargetKind;
import io.effective.retrieval.core.runtime.claims.ClaimEvaluator;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Feature 321 (T012, FR-022a): the review packet's wire form, over the lifted engine.
 *
 * <p><strong>One engine, two wire forms.</strong> {@code assemble_review_context} keeps its shipped
 * {@link ClaimCheck} serialization — including its three-value verdict enum and its
 * {@code List<String>} evidence — while {@code check_facts} serves the six-verdict, typed-evidence
 * model. The engine is NOT made to emit the legacy shape and the packet is NOT migrated to the new
 * one; this adapter is the whole of the difference, and it is what FR-022's byte-identity rests on.
 *
 * <p>The mapping is faithful because the two models line up better than they look:
 * <ul>
 *   <li>{@code SUBJECT_NOT_FOUND} and {@code NOT_REPRESENTABLE} both collapse to
 *       {@code UNVERIFIABLE} — 215 drew no distinction, so re-splitting it on this wire would be a
 *       behavior change wearing a refactor's clothes.</li>
 *   <li>{@link ClaimResult#witnesses()} — not {@code evidence()} — becomes
 *       {@code ClaimCheck.evidence}. 215's "evidence" was always a witness list (offending dependency
 *       FQNs, cycle paths, matched module names), never a source location.</li>
 * </ul>
 *
 * <p>The fixed-template fragment parser stays here rather than moving with the engine: lifting
 * claims out of design-doc prose is a review-packet concern, and general prose extraction remains
 * out of scope (FR-004).
 */
public final class LegacyClaimCheckAdapter {

    /** Feature 215's cap, unchanged. */
    static final int CLAIM_CAP = 50;
    static final int MAX_FRAGMENT_TEXT = 8192;

    // Fixed, bounded templates (no nested quantifiers). Subject is the fragment's mapsTo.
    private static final String IDENT = "([\\w$]+(?:\\.[\\w$]+)*)";
    private static final Pattern DEPENDS_ONLY_ON =
            Pattern.compile("depends only on " + IDENT, Pattern.CASE_INSENSITIVE);
    private static final Pattern NO_CYCLE =
            Pattern.compile("(introduces no cycle|has no cycle|no cycle)", Pattern.CASE_INSENSITIVE);
    private static final Pattern LIVES_IN_LAYER =
            Pattern.compile("(?:lives )?in layer " + IDENT, Pattern.CASE_INSENSITIVE);

    private final ClaimEvaluator evaluator = new ClaimEvaluator();

    /**
     * Feature 215's exact entry point, preserved signature-for-signature so its test suite and the
     * FR-022 golden exercise the LIFTED engine without being rewritten. A test that had to be
     * rewritten to keep passing would prove nothing about the move.
     */
    public ClaimCheck evaluate(GraphSnapshot snapshot, ArchitectureFactsIndex index, ClaimType type,
                               String subjectId, String subjectRef, String value) {
        FactClaim claim = new FactClaim(predicateOf(type),
                ClaimReference.of(subjectId != null ? subjectId : safeRef(subjectRef)),
                null, null, List.of(), null, value, null);
        ClaimResult result = evaluator.evaluateInherited(snapshot, ArchitectureCycleOracle.over(index), claim, subjectId);
        return toLegacy(type, subjectId != null ? subjectId : safeRef(subjectRef), value, result);
    }

    private static String safeRef(String subjectRef) {
        return (subjectRef == null || subjectRef.isBlank()) ? "<unresolved>" : subjectRef;
    }

    private static ClaimPredicate predicateOf(ClaimType type) {
        return switch (type) {
            case DEPENDS_ONLY_ON -> ClaimPredicate.DEPENDS_ONLY_ON;
            case NO_CYCLE -> ClaimPredicate.NO_CYCLE;
            case LIVES_IN_LAYER -> ClaimPredicate.LIVES_IN_LAYER;
        };
    }

    private static ClaimCheck toLegacy(ClaimType type, String subject, String value, ClaimResult r) {
        ClaimVerdict legacy = switch (r.verdict()) {
            case CONFIRMED -> ClaimVerdict.CONFIRMED;
            case REFUTED -> ClaimVerdict.REFUTED;
            // 215 drew no distinction between these; re-splitting them here would be a behavior
            // change disguised as a refactor.
            case SUBJECT_NOT_FOUND, NOT_REPRESENTABLE -> ClaimVerdict.UNVERIFIABLE;
            default -> throw new IllegalStateException(
                    "verdict " + r.verdict().token() + " is unreachable from an inherited predicate");
        };
        // witnesses, NOT evidence: 215's `evidence` field always held semantic tokens.
        return new ClaimCheck(type.token(), subject, value, legacy, r.witnesses(), r.reason());
    }

    /** Lift claims from {@code designDoc} fragments using the fixed templates (FR-004). */
    static List<ClaimInput> parseFragments(List<ReviewFragment> fragments) {
        List<ClaimInput> claims = new ArrayList<>();
        if (fragments == null) {
            return claims;
        }
        for (ReviewFragment fragment : fragments) {
            if (fragment == null || !"designDoc".equals(fragment.type())) {
                continue;
            }
            String mapsTo = fragment.mapsTo();
            if (mapsTo == null || mapsTo.isBlank()) {
                continue; // no subject to fact-check against
            }
            String text = fragment.text() == null ? "" : fragment.text();
            if (text.length() > MAX_FRAGMENT_TEXT) {
                text = text.substring(0, MAX_FRAGMENT_TEXT);
            }
            ReviewTarget subject = new ReviewTarget(mapsTo, TargetKind.ARTIFACT_ID);
            Matcher d = DEPENDS_ONLY_ON.matcher(text);
            if (d.find()) {
                claims.add(new ClaimInput(ClaimType.DEPENDS_ONLY_ON, subject, d.group(1)));
            }
            if (NO_CYCLE.matcher(text).find()) {
                claims.add(new ClaimInput(ClaimType.NO_CYCLE, subject, ""));
            }
            Matcher l = LIVES_IN_LAYER.matcher(text);
            if (l.find()) {
                claims.add(new ClaimInput(ClaimType.LIVES_IN_LAYER, subject, l.group(1)));
            }
        }
        return claims;
    }
}
