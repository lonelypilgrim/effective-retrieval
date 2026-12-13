package io.effective.retrieval.core.api.plugin;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.structure.StructureSection;
import java.util.List;
import java.util.Set;

/**
 * Plugin SPI (Feature 058): contributes compact, domain-aware structure sections
 * for the artifact kinds it owns, consumed by the {@code describe_artifact_structure}
 * surface. Implementations live in plugin modules and register via
 * {@code ServiceLoader}; core declares none (constitution §I).
 *
 * <p>Implementations MUST be pure functions of the artifact's own fields (v1) —
 * no graph access, no I/O — and MUST honor {@link StructureContext#maxItemsPerSection()}.
 * A provider that throws is isolated by the runtime (generic fallback +
 * {@code artifact_structure.provider_error}); it MUST NOT emit raw source, full
 * method bodies, full templates, or full SQL.
 */
public interface StructureProvider {

    /** Stable id of the owning plugin (used for deterministic same-kind ordering). */
    String pluginId();

    /** Artifact kinds this provider enriches. */
    Set<String> supportedKinds();

    /** Compact, bounded, deterministic sections for {@code artifact}. */
    List<StructureSection> sections(Artifact artifact, StructureContext ctx);
}
