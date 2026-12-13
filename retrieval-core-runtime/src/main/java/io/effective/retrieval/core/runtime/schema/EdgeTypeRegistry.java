package io.effective.retrieval.core.runtime.schema;

import io.effective.retrieval.core.api.model.EdgeTypeDeclaration;
import io.effective.retrieval.core.api.model.NamespacedName;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * Feature 178 — the central, deterministic, startup-checked edge-type (link-type) registry in core.
 *
 * <p>Built ONCE from the live plugin descriptors' {@code edgeTypeDeclarations()} SPI on the real
 * production boot path (the {@code RetrievalRuntimeFactory(List<RetrievalPlugin>)} constructor), it
 * holds, per edge type, an {@link EdgeTypeDescriptor} {@code {name, owningPlugins, description,
 * confidenceClass, version}}. v1 (Option C, plugin-first) freezes only the NAME vocabulary and the
 * owning-plugins, BOTH derived from the plugins' declarations; core hardcodes NO framework-specific
 * metadata. The one synthetic core-owned entry is the {@code manual.*} reserved prefix.
 *
 * <p>The build is a pure function of the descriptor set and is deterministic across JVMs: entries are
 * stored in a {@link TreeMap} (sorted by name) and {@code owningPlugins} lists are sorted — NO
 * {@code Map.copyOf} (the 173 per-JVM hash-seed reseed lesson). It hard-fails with
 * {@link IllegalStateException} (FR-004a) on a declared-metadata inconsistency: conflicting metadata
 * for the same name across co-declarers, or a malformed declaration (blank name, name failing
 * {@link NamespacedName#requireValid}, unknown {@code confidenceClass} token). Legal co-declaration
 * with identical metadata (e.g. {@code has_risk} × 4) validates cleanly.
 */
public final class EdgeTypeRegistry {

    /** The synthetic core-owned reserved prefix for project-supplied manual links (FR-009). */
    public static final String MANUAL_PREFIX = "manual.";

    private static final String MANUAL_RESERVED_NAME = "manual.*";
    private static final String CORE_OWNER = "core";

    private static final Set<String> VALID_CONFIDENCE_CLASSES =
            Set.of("EXACT", "INFERRED", "HEURISTIC", "MANUAL", "varies");

    private final Map<String, EdgeTypeDescriptor> byName;

    private EdgeTypeRegistry(Map<String, EdgeTypeDescriptor> byName) {
        this.byName = byName;
    }

    /**
     * Build the registry from the given descriptors, registering each declared name into the shared
     * {@link SchemaRegistry} bare-name authority (no parallel name-set). Deterministic; throws
     * {@link IllegalStateException} on a declared-metadata conflict or malformed declaration (FR-004a).
     */
    public static EdgeTypeRegistry build(List<PluginDescriptor> descriptors, SchemaRegistry schema) {
        // Sorted accumulation keyed by name → deterministic ordering independent of plugin iteration
        // order and JVM hash seed (173 lesson: no Map.copyOf).
        Map<String, Accumulator> acc = new TreeMap<>();
        List<PluginDescriptor> safeDescriptors = descriptors == null ? List.of() : descriptors;
        for (PluginDescriptor descriptor : safeDescriptors) {
            String owner = descriptor.id();
            for (EdgeTypeDeclaration declaration : descriptor.edgeTypeDeclarations()) {
                String name = NamespacedName.requireValid(declaration.name(), "link type");
                String confidenceClass = declaration.confidenceClass();
                if (!VALID_CONFIDENCE_CLASSES.contains(confidenceClass)) {
                    throw new IllegalStateException("Edge type '" + name + "' declared by plugin '" + owner
                            + "' has an unknown confidenceClass token '" + confidenceClass
                            + "'; must be one of " + new TreeSet<>(VALID_CONFIDENCE_CLASSES));
                }
                String description = declaration.description();
                int version = declaration.version();
                if (schema != null) {
                    schema.registerLinkType(name);
                }
                boolean reportWhenDropped = declaration.reportWhenDropped();
                io.effective.retrieval.core.api.model.claims.NegativeClaimPosture posture =
                        declaration.negativeClaimPosture();
                Accumulator existing = acc.get(name);
                if (existing == null) {
                    acc.put(name, new Accumulator(name, owner, description, confidenceClass, version,
                            reportWhenDropped, posture));
                } else {
                    existing.merge(owner, description, confidenceClass, version, reportWhenDropped, posture);
                }
            }
        }

        Map<String, EdgeTypeDescriptor> result = new TreeMap<>();
        for (Map.Entry<String, Accumulator> entry : acc.entrySet()) {
            result.put(entry.getKey(), entry.getValue().toDescriptor());
        }
        // The single synthetic core-owned reserved-prefix entry (FR-009).
        result.put(MANUAL_RESERVED_NAME,
                new EdgeTypeDescriptor(MANUAL_RESERVED_NAME, List.of(CORE_OWNER), "", "MANUAL", 1));
        return new EdgeTypeRegistry(result);
    }

    /** All entries, sorted by name (deterministic). */
    public List<EdgeTypeDescriptor> all() {
        return new ArrayList<>(byName.values());
    }

    /** Look up a single entry by name; defined absent result for an unknown name (never throws). */
    public Optional<EdgeTypeDescriptor> lookup(String name) {
        if (name == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(byName.get(name));
    }

    /** The declared engine edge-type names (excludes the {@code manual.*} reserved wildcard entry). */
    public Set<String> knownTypes() {
        Set<String> names = new TreeSet<>(byName.keySet());
        names.remove(MANUAL_RESERVED_NAME);
        return names;
    }

    /** FR-009: a declared engine type OR any {@code manual.}-prefixed project-supplied type. */
    public boolean isKnownType(String type) {
        if (type == null) {
            return false;
        }
        return knownTypes().contains(type) || type.startsWith(MANUAL_PREFIX);
    }

    /** Mutable per-name accumulator that detects conflicting metadata across co-declarers. */
    private static final class Accumulator {
        private final String name;
        private final TreeSet<String> owners = new TreeSet<>();
        private final String description;
        private final String confidenceClass;
        private final int version;
        // Feature 268 (FR-011): additive opt-in. NOT part of the conflict check (it is advisory metadata, not
        // a contract clash); OR-merged across co-declarers so a type any owner marks reportable is reportable.
        private boolean reportWhenDropped;
        // Feature 321 (FR-019): OPEN-WINS across co-declarers, the INVERSE of reportWhenDropped's OR.
        // CLOSED asserts the producer enumerates this relation completely, so one co-declarer declining
        // that assertion must win — otherwise one plugin's completeness claim speaks for another's
        // extractor. Do not "fix" this to match the OR above by analogy.
        private io.effective.retrieval.core.api.model.claims.NegativeClaimPosture negativeClaimPosture;

        Accumulator(String name, String owner, String description, String confidenceClass, int version,
                    boolean reportWhenDropped,
                    io.effective.retrieval.core.api.model.claims.NegativeClaimPosture posture) {
            this.name = name;
            this.owners.add(owner);
            this.description = description;
            this.confidenceClass = confidenceClass;
            this.version = version;
            this.reportWhenDropped = reportWhenDropped;
            this.negativeClaimPosture = posture;
        }

        void merge(String owner, String description, String confidenceClass, int version,
                   boolean reportWhenDropped,
                   io.effective.retrieval.core.api.model.claims.NegativeClaimPosture posture) {
            if (!this.description.equals(description) || !this.confidenceClass.equals(confidenceClass)
                    || this.version != version) {
                throw new IllegalStateException("Edge type '" + name + "' is co-declared with CONFLICTING metadata: "
                        + "plugins " + owners + " declare {description='" + this.description + "', confidenceClass='"
                        + this.confidenceClass + "', version=" + this.version + "} but plugin '" + owner
                        + "' declares {description='" + description + "', confidenceClass='" + confidenceClass
                        + "', version=" + version + "}");
            }
            owners.add(owner);
            this.reportWhenDropped = this.reportWhenDropped || reportWhenDropped;
            this.negativeClaimPosture = io.effective.retrieval.core.api.model.claims
                    .NegativeClaimPosture.merge(this.negativeClaimPosture, posture);
        }

        EdgeTypeDescriptor toDescriptor() {
            return new EdgeTypeDescriptor(name, List.copyOf(owners), description, confidenceClass, version,
                    reportWhenDropped, negativeClaimPosture);
        }
    }
}
