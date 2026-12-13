package io.effective.retrieval.mcp.madd;

/**
 * Feature 179 (data-model / FR-012, FR-033) — what payload content a cache entry retains and thus
 * what deliveries are shapeable from cache.
 *
 * <ul>
 *   <li>{@link #PAYLOAD_FULL} — canonical bytes include source fragments (e.g. an
 *       {@code assemble_fix_context} call that emitted source bodies).</li>
 *   <li>{@link #PAYLOAD_NO_SOURCE} — canonical bytes are a full result but contained no source.</li>
 *   <li>{@link #METADATA_ONLY} — reserved for a future per-tool opt-in (FR-033 deferred follow-up);
 *       NOT a v1 caching default.</li>
 * </ul>
 *
 * <p>The mode is RECORDED on the entry and DISCLOSED on reads; {@code summary}/{@code payloadNoSource}
 * are read-time DELIVERY shapings, not caching choices (FR-033).
 */
public enum CacheMode {
    METADATA_ONLY("metadataOnly"),
    PAYLOAD_NO_SOURCE("payloadNoSource"),
    PAYLOAD_FULL("payloadFull");

    private final String wire;

    CacheMode(String wire) {
        this.wire = wire;
    }

    /** The camelCase wire token used in the envelope (matches the schema enum). */
    public String wire() {
        return wire;
    }
}
