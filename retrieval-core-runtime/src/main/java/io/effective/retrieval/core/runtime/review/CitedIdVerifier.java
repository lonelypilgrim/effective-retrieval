package io.effective.retrieval.core.runtime.review;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.review.AdvisoryComment;
import io.effective.retrieval.core.api.model.review.AdvisoryZone;
import io.effective.retrieval.core.api.model.review.GroundingStatus;
import io.effective.retrieval.core.api.model.review.VerifierReport;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Feature 216 (RC3): deterministically validates every cited artifact ID in an executor-produced
 * {@link AdvisoryZone} against the live {@link GraphSnapshot}, stamps each comment
 * {@code VERIFIED|PARTIAL|UNRESOLVED}, and applies the policy:
 * <ul>
 *   <li>{@code annotate-and-downgrade} (default): keep every comment, flagged with its grounding;</li>
 *   <li>{@code reject}: drop any comment with an unresolved cited ID.</li>
 * </ul>
 * An ID resolves IFF {@code snapshot.exists(id.strip())} OR (feature 223) its normalized form names a real
 * packet fact in the {@link PacketFactIndex} (architecture facts + claim checks) OR (feature 227) the
 * {@link ArtifactCitationNormalizer} canonicalizes its non-canonical FORM to exactly one real entity — in
 * which case the CANONICAL id replaces the raw form IN PLACE in the comment's ordered cited set. IDs are
 * de-duplicated per comment; a comment with no cited IDs is {@code UNRESOLVED}. Converts the executor's
 * un-stamped zone into a grounded, checkable one plus a {@link VerifierReport}.
 *
 * <p>Feature 227: the normalizer is built ONCE per {@code verify} call ({@code snapshot.artifacts()} consumed
 * exactly once) and consulted ONLY on the would-be-UNRESOLVED branch, so canonical + 223-fact citations are
 * byte-for-byte unchanged.
 */
public final class CitedIdVerifier {

    public AdvisoryZone verify(AdvisoryZone raw, GraphSnapshot snapshot, PacketFactIndex factIndex,
            String policy) {
        if (raw == null) {
            return null;
        }
        boolean reject = VerifierReport.POLICY_REJECT.equals(policy);
        // Feature 227: built ONCE before the comment loop — snapshot.artifacts() is consumed exactly once (D8).
        ArtifactCitationNormalizer normalizer = ArtifactCitationNormalizer.of(snapshot, factIndex);
        List<AdvisoryComment> kept = new ArrayList<>();
        int total = 0;
        int fullyGrounded = 0;
        int withUnresolved = 0;
        int rejected = 0;
        for (AdvisoryComment c : raw.comments()) {
            total++;
            // Insertion-ordered cited set; canonical substitution preserves the raw token's position (D5).
            Set<String> cited = new LinkedHashSet<>();
            List<String> unresolved = new ArrayList<>();
            for (String id : c.citedIds()) {
                if (id == null || id.strip().isEmpty()) {
                    continue;
                }
                String stripped = id.strip();
                if (snapshot.exists(stripped) || factIndex.contains(PacketFactIndex.normalize(stripped))) {
                    cited.add(stripped); // UNCHANGED (AC5): canonical / 223-fact id recorded verbatim.
                    continue;
                }
                Optional<String> canonical = normalizer.normalize(stripped); // would-be-UNRESOLVED branch.
                if (canonical.isPresent()) {
                    cited.add(canonical.get()); // (AC1/AC2): record CANONICAL id in place (D4/D5).
                } else if (cited.add(stripped)) {
                    unresolved.add(stripped); // (AC3/AC4): keep raw, mark unresolved (dedup-safe).
                }
            }
            GroundingStatus grounding;
            if (cited.isEmpty() || unresolved.size() == cited.size()) {
                grounding = GroundingStatus.UNRESOLVED;
            } else if (unresolved.isEmpty()) {
                grounding = GroundingStatus.VERIFIED;
            } else {
                grounding = GroundingStatus.PARTIAL;
            }
            if (grounding == GroundingStatus.VERIFIED) {
                fullyGrounded++;
            } else {
                withUnresolved++;
            }
            boolean hasUnresolvedId = !unresolved.isEmpty() || cited.isEmpty();
            if (reject && hasUnresolvedId) {
                rejected++;
                continue;
            }
            kept.add(new AdvisoryComment(c.dimension(), c.severity(), c.message(),
                    List.copyOf(cited), grounding, List.copyOf(unresolved)));
        }
        String appliedPolicy = reject ? VerifierReport.POLICY_REJECT : VerifierReport.POLICY_ANNOTATE;
        VerifierReport report = new VerifierReport(total, fullyGrounded, withUnresolved, rejected, appliedPolicy);
        return new AdvisoryZone(AdvisoryZone.PROVENANCE, raw.producedBy(), kept, report, raw.disclaimer(),
                raw.truncated(), raw.omittedCount());
    }
}
