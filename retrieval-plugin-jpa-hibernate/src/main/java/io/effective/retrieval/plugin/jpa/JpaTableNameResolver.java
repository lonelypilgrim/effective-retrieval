package io.effective.retrieval.plugin.jpa;

import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.DatabaseTableIdentity;
import io.effective.retrieval.core.api.model.Evidence;
import java.nio.file.Path;
import java.util.Optional;

final class JpaTableNameResolver {
    private JpaTableNameResolver() {
    }

    static TableMapping resolve(
            ClassOrInterfaceDeclaration type,
            JpaAnnotationNameResolver resolver,
            Path projectRoot,
            Path file,
            AnnotationExpr entityAnnotation,
            Evidence entityEvidence
    ) {
        return resolve(type, resolver, projectRoot, file, entityAnnotation, entityEvidence,
                new JpaAttributeReader(null, projectRoot, file, "", new java.util.ArrayList<>()));
    }

    /**
     * Feature 517 (plan D6): names fold through {@code attributes}. An unfoldable {@code @Table.name} or
     * {@code @Entity.name} keeps today's fallback, {@code INFERRED}, with a reason that names the operand;
     * an unfoldable schema or catalog is omitted.
     */
    static TableMapping resolve(
            ClassOrInterfaceDeclaration type,
            JpaAnnotationNameResolver resolver,
            Path projectRoot,
            Path file,
            AnnotationExpr entityAnnotation,
            Evidence entityEvidence,
            JpaAttributeReader attributes
    ) {
        JpaAttributeReader.AttributeValue entityValue = attributes.read(entityAnnotation, "name");
        if (entityValue == JpaAttributeReader.AttributeValue.ABSENT) {
            entityValue = attributes.read(entityAnnotation, "value");
        }
        String entityName = entityValue.nonBlank().orElse(type.getNameAsString());
        String entityRefusal = entityValue.unfoldable()
                ? "@Entity.name is not a foldable constant: " + entityValue.refusedOperand() : null;
        Optional<AnnotationExpr> table = type.getAnnotations().stream().filter(resolver::isTable).findFirst();
        if (table.isPresent()) {
            AnnotationExpr tableAnnotation = table.get();
            JpaAttributeReader.AttributeValue nameValue = attributes.read(tableAnnotation, "name");
            Optional<String> explicitName = nameValue.nonBlank();
            String schema = attributes.read(tableAnnotation, "schema").nonBlank().orElse(null);
            String catalog = attributes.read(tableAnnotation, "catalog").nonBlank().orElse(null);
            if (explicitName.isPresent()) {
                String tableName = explicitName.get();
                Evidence evidence = JpaEvidenceFactory.exact(projectRoot, file, tableAnnotation,
                        "@Table " + tableName, "Explicit JPA table mapping", Confidence.EXACT);
                return new TableMapping(entityName, tableName, schema, catalog,
                        DatabaseTableIdentity.qualified(catalog, schema, tableName, "jpa.table"),
                        Confidence.EXACT,
                        "Explicit @Table(name) mapping", evidence);
            }
            String reason = nameValue.unfoldable()
                    ? "@Table.name is not a foldable constant: " + nameValue.refusedOperand()
                    : entityRefusal != null ? entityRefusal
                    : "Inferred JPA table mapping from entity name because @Table.name is absent or blank";
            return new TableMapping(entityName, entityName, schema, catalog,
                    DatabaseTableIdentity.qualified(catalog, schema, entityName, "jpa.table"),
                    Confidence.INFERRED, reason, entityEvidence);
        }
        return new TableMapping(entityName, entityName, null, null,
                DatabaseTableIdentity.unqualified(entityName, "jpa.table"),
                Confidence.INFERRED,
                entityRefusal != null ? entityRefusal : "Inferred JPA table mapping from entity name", entityEvidence);
    }

    record TableMapping(
            String entityName,
            String tableName,
            String schema,
            String catalog,
            DatabaseTableIdentity identity,
            Confidence confidence,
            String reason,
            Evidence evidence
    ) {
    }
}
