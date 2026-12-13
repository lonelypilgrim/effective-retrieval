package io.effective.retrieval.core.api.model.review;

/**
 * Feature 215 (RC2b): a caller-supplied (or designDoc-parsed) architecture claim to fact-check.
 *
 * @param type    the claim family
 * @param subject the artifact the claim is about (resolved like a {@link ReviewTarget})
 * @param value   the asserted value: the allowed dependency identifier/prefix (depends-only-on), ignored
 *                (no-cycle), or the layer/module/role name (lives-in-layer)
 */
public record ClaimInput(ClaimType type, ReviewTarget subject, String value) {
    public ClaimInput {
        value = value == null ? "" : value.trim();
    }
}
