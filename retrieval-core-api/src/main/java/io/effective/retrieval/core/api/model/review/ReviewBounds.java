package io.effective.retrieval.core.api.model.review;

/**
 * Feature 212 (RC1a): the bounds applied to a {@link ReviewPacket}.
 *
 * @param maxContextItems    the total item budget applied
 * @param perSectionCap      the per-section cap applied
 * @param maxResponseSize    the soft response byte bound applied
 * @param serializedByteSize the EXACT emitted wire byte size (fixed-point stamped)
 */
public record ReviewBounds(
        int maxContextItems,
        int perSectionCap,
        int maxResponseSize,
        int serializedByteSize) {
}
