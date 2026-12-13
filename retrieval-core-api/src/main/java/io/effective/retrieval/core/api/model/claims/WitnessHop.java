package io.effective.retrieval.core.api.model.claims;

import java.util.Objects;

/**
 * Feature 496 (FR-001, data-model.md): one link of the path that confirmed a {@code reaches} claim.
 *
 * <p>{@code evidence} is exactly one item, never an array: the link's first source location, or the structural
 * marker {@code "link carries no source location"}. A hop is never dropped for lacking evidence.
 *
 * @param from     the link's source artifact id
 * @param to       the link's target artifact id
 * @param type     the link's type
 * @param evidence where to look for this hop
 */
public record WitnessHop(String from, String to, String type, ClaimEvidence evidence) {

    public WitnessHop {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(evidence, "evidence");
    }
}
