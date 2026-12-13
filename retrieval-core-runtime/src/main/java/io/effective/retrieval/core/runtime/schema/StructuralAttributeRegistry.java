package io.effective.retrieval.core.runtime.schema;

import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import io.effective.retrieval.core.api.model.structural.StructuralSearchDiagnosticCodes;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * Feature 272 — the central, deterministic, startup-checked structural-attribute registry. Mirrors
 * {@link EdgeTypeRegistry}: built ONCE from the live plugin descriptors' {@code structuralAttributes()}
 * SPI on the real production boot path, it is the SINGLE source of truth consumed by BOTH the generic
 * Lucene indexer (via {@link #projection()}) and (Increment 2) the query validator — so the set of
 * indexed attributes and the set of queryable attributes can never drift.
 *
 * <p>Determinism: declarations are accumulated keyed by {@code (kind, attribute)} in {@link TreeMap}s
 * (sorted by kind, then attribute) — independent of plugin iteration order and the JVM hash seed (no
 * {@code Map.copyOf}, the 173 lesson).
 *
 * <p>Fail-fast at build (FR-013), with stable {@link StructuralSearchDiagnosticCodes} embedded in the
 * {@link IllegalStateException} message:
 * <ul>
 *   <li>{@code structural_attribute_unknown_kind} — a declared kind is not a registered artifact kind;</li>
 *   <li>{@code structural_attribute_illegal_key} — the attribute key is blank, equals the reserved
 *       {@code kind}, or contains a {@code .} / Lucene wildcard metachar ({@code *}/{@code ?}), which
 *       would break the injective {@code attr.<key>} field name;</li>
 *   <li>{@code structural_attribute_conflict} — two declarations of the same {@code (kind, attribute)}
 *       differ in cardinality/matchStyle/confidence (byte-identical re-declarations ARE allowed for
 *       shared kinds with multiple plugin owners, e.g. {@code db.table}).</li>
 * </ul>
 */
public final class StructuralAttributeRegistry {

    /** The reserved leaf key that names the artifact kind, not a declared attribute. */
    private static final String RESERVED_KIND_KEY = "kind";

    /** kind -> (attribute -> declaration), both keys sorted for determinism. */
    private final Map<String, Map<String, StructuralAttribute>> byKind;
    /** attribute -> declared-for-some-kind (FR-008 empty-kind-context validation). */
    private final Set<String> declaredAttributes;

    private StructuralAttributeRegistry(Map<String, Map<String, StructuralAttribute>> byKind,
            Set<String> declaredAttributes) {
        this.byKind = byKind;
        this.declaredAttributes = declaredAttributes;
    }

    /**
     * Build the registry from the given descriptors, validating each declaration against the set of
     * registered artifact kinds. Deterministic; throws {@link IllegalStateException} on any unknown
     * kind, illegal key, or conflicting re-declaration (FR-013).
     */
    public static StructuralAttributeRegistry build(List<PluginDescriptor> descriptors,
            Set<String> registeredKinds) {
        Map<String, Map<String, StructuralAttribute>> acc = new TreeMap<>();
        Set<String> registered = registeredKinds == null ? Set.of() : registeredKinds;
        List<PluginDescriptor> safeDescriptors = descriptors == null ? List.of() : descriptors;
        for (PluginDescriptor descriptor : safeDescriptors) {
            for (StructuralAttribute declaration : descriptor.structuralAttributes()) {
                validateKey(declaration);
                if (!registered.contains(declaration.kind())) {
                    throw new IllegalStateException(StructuralSearchDiagnosticCodes.ATTRIBUTE_UNKNOWN_KIND
                            + ": structural attribute '" + declaration.attribute() + "' declared by plugin '"
                            + descriptor.id() + "' targets unregistered artifact kind '" + declaration.kind() + "'");
                }
                Map<String, StructuralAttribute> attrs = acc.computeIfAbsent(declaration.kind(),
                        unused -> new TreeMap<>());
                StructuralAttribute existing = attrs.get(declaration.attribute());
                if (existing == null) {
                    attrs.put(declaration.attribute(), declaration);
                } else if (!existing.equals(declaration)) {
                    throw new IllegalStateException(StructuralSearchDiagnosticCodes.ATTRIBUTE_CONFLICT
                            + ": structural attribute (" + declaration.kind() + ", " + declaration.attribute()
                            + ") is co-declared with CONFLICTING metadata: {cardinality=" + existing.cardinality()
                            + ", matchStyle=" + existing.matchStyle() + ", confidence=" + existing.confidence()
                            + "} vs plugin '" + descriptor.id() + "' {cardinality=" + declaration.cardinality()
                            + ", matchStyle=" + declaration.matchStyle() + ", confidence=" + declaration.confidence()
                            + "}");
                }
            }
        }
        Set<String> declaredAttributes = new java.util.TreeSet<>();
        for (Map<String, StructuralAttribute> attrs : acc.values()) {
            declaredAttributes.addAll(attrs.keySet());
        }
        return new StructuralAttributeRegistry(acc, declaredAttributes);
    }

    private static void validateKey(StructuralAttribute declaration) {
        String attribute = declaration.attribute();
        // The record compact-constructor already rejects null/blank; defensive re-check + reserved/charset.
        if (attribute == null || attribute.isBlank()) {
            throw illegalKey(declaration, "is blank");
        }
        if (RESERVED_KIND_KEY.equals(attribute)) {
            throw illegalKey(declaration, "equals the reserved 'kind' key");
        }
        if (attribute.indexOf('.') >= 0) {
            throw illegalKey(declaration, "contains a '.'");
        }
        if (attribute.indexOf('*') >= 0 || attribute.indexOf('?') >= 0) {
            throw illegalKey(declaration, "contains a wildcard metacharacter ('*' or '?')");
        }
    }

    private static IllegalStateException illegalKey(StructuralAttribute declaration, String reason) {
        return new IllegalStateException(StructuralSearchDiagnosticCodes.ATTRIBUTE_ILLEGAL_KEY
                + ": structural attribute key '" + declaration.attribute() + "' for kind '"
                + declaration.kind() + "' " + reason + " (attr.<key> must stay an injective Lucene field name)");
    }

    /** The declared attributes for {@code kind}, sorted by attribute name (deterministic; never null). */
    public List<StructuralAttribute> attributesFor(String kind) {
        Map<String, StructuralAttribute> attrs = byKind.get(kind);
        return attrs == null ? List.of() : new ArrayList<>(attrs.values());
    }

    /** The declaration for a {@code (kind, attribute)} pair, or empty when not declared. */
    public Optional<StructuralAttribute> lookup(String kind, String attribute) {
        Map<String, StructuralAttribute> attrs = byKind.get(kind);
        if (attrs == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(attrs.get(attribute));
    }

    /** FR-008: whether {@code attribute} is declared for ANY kind (empty-kind-context validation). */
    public boolean isDeclaredForSomeKind(String attribute) {
        return declaredAttributes.contains(attribute);
    }

    /**
     * The boundary-safe projection handed to {@code retrieval-index-lucene}: kind -> declared attributes
     * (core-api records only). A new {@link LinkedHashMap} of fresh lists so a consumer can never mutate
     * the registry's internal state.
     */
    public Map<String, List<StructuralAttribute>> projection() {
        Map<String, List<StructuralAttribute>> projection = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, StructuralAttribute>> entry : byKind.entrySet()) {
            projection.put(entry.getKey(), new ArrayList<>(entry.getValue().values()));
        }
        return projection;
    }
}
