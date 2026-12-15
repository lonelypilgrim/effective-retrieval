package io.effective.retrieval.core.api.model.review;

import io.effective.retrieval.core.api.model.TestReferences;
import java.util.Map;
import java.util.Objects;

/**
 * Feature 212 (RC1a): the top-level deterministic deliverable of {@code assemble_review_context}.
 *
 * <p>The wire envelope is two zones {@code { meta, deterministic }} plus, ONLY when an LLM executor ran
 * (feature 216/RC3), a non-authoritative {@code advisory} zone. {@code advisory} is null in packet-only mode
 * so the response is byte-identical to the deterministic path (FR-004/FR-011); the wire emits the key only
 * when the zone is present (presence-of-key is the first provenance signal).
 *
 * <p>Feature 218 added an internal {@code fragments} section carrying the real auto-retrieved source bodies fed
 * to the executor. Feature 232 (RC3.2) adds a {@code fragmentManifest} slot: the DRAFT packet (fed to the
 * executor) keeps the full {@code fragments} bodies, while the FINAL returned packet sets {@code fragments=null}
 * and carries the slim {@code fragmentManifest} instead — so the response is bounded/auditable without the
 * bodies. Packet-only: both {@code fragments} and {@code fragmentManifest} are null → byte-identical.
 *
 * @param meta            the always-present meta block
 * @param deterministic   the always-present deterministic zone
 * @param advisory        the non-authoritative LLM-advisory zone (RC3), or {@code null} in packet-only mode
 * @param fragments       the internal full-body section fed to the executor (draft packet), or {@code null}
 * @param fragmentManifest the slim manifest returned to the caller (final packet), or {@code null}
 */
public record ReviewPacket(ReviewMeta meta, DeterministicZone deterministic, AdvisoryZone advisory,
                           FragmentsSection fragments, FragmentManifest fragmentManifest,
                           @java.beans.Transient Map<Integer,TestReferences> testReferences) {
    /** Keep the executor's deterministic input unchanged. Only the final wire includes these target slots. */
    public ReviewPacket(ReviewMeta meta, DeterministicZone deterministic, AdvisoryZone advisory,
                        FragmentsSection fragments, FragmentManifest fragmentManifest) {
        this(meta,deterministic,advisory,fragments,fragmentManifest,Map.of());
    }

    public ReviewPacket {
        testReferences = Map.copyOf(testReferences);
        meta = Objects.requireNonNull(meta, "meta");
        deterministic = Objects.requireNonNull(deterministic, "deterministic");
    }

    /** Back-compat 2-arg constructor (packet-only; no advisory zone, no fragments, no manifest). */
    public ReviewPacket(ReviewMeta meta, DeterministicZone deterministic) {
        this(meta, deterministic, null, null, null);
    }

    /**
     * Feature 218 back-compat 3-arg constructor (advisory zone but no fragments section) — keeps every
     * pre-218 {@code new ReviewPacket(meta, zone, advisory)} call site compiling unchanged.
     */
    public ReviewPacket(ReviewMeta meta, DeterministicZone deterministic, AdvisoryZone advisory) {
        this(meta, deterministic, advisory, null, null);
    }

    /**
     * Feature 218 back-compat 4-arg constructor (advisory zone + fragments bodies, no manifest) — keeps every
     * pre-232 {@code new ReviewPacket(meta, zone, advisory, fragments)} call site compiling unchanged.
     */
    public ReviewPacket(ReviewMeta meta, DeterministicZone deterministic, AdvisoryZone advisory,
                        FragmentsSection fragments) {
        this(meta, deterministic, advisory, fragments, null);
    }
}
