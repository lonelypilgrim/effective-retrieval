package io.effective.retrieval.core.api.model.structural;

import io.effective.retrieval.core.api.model.Confidence;

/**
 * Feature 272 — a plugin's declaration that a {@code (kind, attribute)} pair is structurally
 * searchable (the SPI a plugin returns from {@code PluginDescriptor.structuralAttributes()}).
 *
 * <p>{@code attribute} is a top-level {@link io.effective.retrieval.core.api.model.Artifact}
 * component ({@code name}/{@code qualifiedName}) OR a {@code fields} map key — the queryable leaf
 * key. The indexed Lucene field name is {@code "attr." + attribute} (normative; the same rule used
 * by the query compiler).
 *
 * <p>{@code confidence} is the band reported for a match on this attribute (default {@code EXACT}
 * for parsed declarations; a plugin declaring an enriched/inferred attribute sets the true band).
 *
 * <p>Compact-constructor validation rejects a blank {@code kind} or {@code attribute} and a null
 * {@code cardinality}/{@code matchStyle}/{@code confidence}. The registry
 * ({@code StructuralAttributeRegistry}) enforces the remaining cross-declaration rules (registered
 * kind, key charset, conflict detection).
 */
public record StructuralAttribute(
        String kind,
        String attribute,
        Cardinality cardinality,
        MatchStyle matchStyle,
        Confidence confidence
) {
    public StructuralAttribute {
        if (kind == null || kind.isBlank()) {
            throw new IllegalArgumentException("structural attribute kind is required");
        }
        if (attribute == null || attribute.isBlank()) {
            throw new IllegalArgumentException("structural attribute attribute is required");
        }
        if (cardinality == null) {
            throw new IllegalArgumentException("structural attribute cardinality is required");
        }
        if (matchStyle == null) {
            throw new IllegalArgumentException("structural attribute matchStyle is required");
        }
        if (confidence == null) {
            throw new IllegalArgumentException("structural attribute confidence is required");
        }
    }

    /** Convenience overload defaulting {@code confidence} to {@link Confidence#EXACT}. */
    public StructuralAttribute(String kind, String attribute, Cardinality cardinality, MatchStyle matchStyle) {
        this(kind, attribute, cardinality, matchStyle, Confidence.EXACT);
    }
}
