package io.effective.retrieval.plugin.jpa;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import java.nio.file.Path;
import java.util.List;

record JpaEntityMetadata(
        String id,
        String simpleName,
        String qualifiedName,
        String entityName,
        String annotationType,
        JpaTableNameResolver.TableMapping tableMapping,
        List<java.util.Map<String, Object>> columns,
        List<java.util.Map<String, Object>> relationships,
        Path projectRoot,
        Path file,
        String sourceRoot,
        String module,
        boolean testScope,
        Evidence entityEvidence,
        Confidence confidence,
        String generationId
) {
    JpaEntityMetadata {
        columns = List.copyOf(columns == null ? List.of() : columns);
        relationships = List.copyOf(relationships == null ? List.of() : relationships);
    }
}
