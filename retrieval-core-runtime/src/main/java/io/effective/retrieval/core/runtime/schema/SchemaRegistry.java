package io.effective.retrieval.core.runtime.schema;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.NamespacedName;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class SchemaRegistry {
    private final Set<String> diagnosticCodes = new HashSet<>(Set.of(
            "artifact.not_found",
            "generation.not_indexed",
            "request.invalid_parameter",
            "plugin.not_available",
            "plugin.invalid_descriptor",
            "plugin.optional_missing",
            "plugin.required_missing",
            "plugin.unknown_diagnostic_code",
            "profile.excluded_required_file",
            "sql.parse_failure",
            "sql.reduced_precision",
            "spring.injection_ambiguous",
            "mybatis.dynamic_sql_unresolved",
            "mybatis.xml_parse_failure",
            "graph.traversal_depth_exceeded",
            "schema.artifact_id_collision",
            "graph.contradictory_access",
            "graph.stale_generation",
            "index.partial_failure",
            "docs.unsafe_markdown_stripped",
            // Feature 272: structural_search registry-startup + index-time diagnostic codes.
            "structural_search.structural_attribute_conflict",
            "structural_search.structural_attribute_illegal_key",
            "structural_search.structural_attribute_unknown_kind",
            "structural_search.non_scalar_attribute",
            // Feature 272 (Increment 2): validator-rejection codes (FR-007..FR-010c).
            "structural_search.unknown_attribute",
            "structural_search.attribute_kind_mismatch",
            "structural_search.contradictory_kind",
            "structural_search.glob_on_exact_attribute",
            "structural_search.unbounded_predicate",
            "structural_search.predicate_too_large",
            "structural_search.malformed_predicate",
            // Feature 272 (Increment 2): advisory runtime diagnostic — fires on a SUCCESSFUL execution
            // (a leading-wildcard-only branch), NOT a rejection (G2/D4).
            "structural_search.leading_wildcard_scan"
    ));
    private final Set<String> artifactKinds = new HashSet<>();
    private final Set<String> linkTypes = new HashSet<>();

    public void registerArtifactKind(String kind) {
        artifactKinds.add(NamespacedName.requireValid(kind, "artifact kind"));
    }

    public void registerLinkType(String linkType) {
        linkTypes.add(NamespacedName.requireValid(linkType, "link type"));
    }

    public void registerDiagnosticCode(String code) {
        if (!diagnosticCodes.add(NamespacedName.requireValid(code, "diagnostic code"))) {
            throw new IllegalArgumentException("Duplicate diagnostic code: " + code);
        }
    }

    public boolean isKnownDiagnostic(String code) {
        return diagnosticCodes.contains(code);
    }

    public Diagnostic normalizeDiagnostic(Diagnostic diagnostic) {
        if (isKnownDiagnostic(diagnostic.code())) {
            return diagnostic;
        }
        return diagnostic.withCode("plugin.unknown_diagnostic_code", DiagnosticSeverity.WARN,
                "Plugin emitted unknown diagnostic code: " + diagnostic.code(),
                Map.of("originalCode", diagnostic.code()));
    }

    public List<String> artifactKinds() {
        return artifactKinds.stream().sorted().toList();
    }

    public List<String> linkTypes() {
        return linkTypes.stream().sorted().toList();
    }
}
