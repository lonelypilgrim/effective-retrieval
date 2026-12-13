package io.effective.retrieval.plugin.jpa;

import com.github.javaparser.ast.body.ClassOrInterfaceDeclaration;
import com.github.javaparser.ast.body.FieldDeclaration;
import com.github.javaparser.ast.body.VariableDeclarator;
import com.github.javaparser.ast.expr.AnnotationExpr;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

final class JpaColumnMetadataExtractor {
    List<Map<String, Object>> columns(
            ClassOrInterfaceDeclaration type,
            JpaAnnotationNameResolver resolver,
            Path projectRoot,
            Path file
    ) {
        return columns(type, resolver, projectRoot, file,
                new JpaAttributeReader(null, projectRoot, file, "", new ArrayList<>()));
    }

    /** Feature 517 (plan D6): {@code @Column.name} folds through {@code attributes}; unfoldable is omitted. */
    List<Map<String, Object>> columns(
            ClassOrInterfaceDeclaration type,
            JpaAnnotationNameResolver resolver,
            Path projectRoot,
            Path file,
            JpaAttributeReader attributes
    ) {
        List<Map<String, Object>> columns = new ArrayList<>();
        for (FieldDeclaration field : type.getFields()) {
            boolean primaryKey = field.getAnnotations().stream().anyMatch(resolver::isId);
            Optional<AnnotationExpr> column = field.getAnnotations().stream().filter(resolver::isColumn).findFirst();
            if (!primaryKey && column.isEmpty()) {
                continue;
            }
            for (VariableDeclarator variable : field.getVariables()) {
                Map<String, Object> metadata = new LinkedHashMap<>();
                metadata.put("fieldName", variable.getNameAsString());
                metadata.put("fieldType", variable.getType().asString());
                metadata.put("primaryKey", primaryKey);
                column.flatMap(annotation -> attributes.read(annotation, "name").nonBlank())
                        .ifPresent(value -> metadata.put("columnName", value));
                column.flatMap(annotation -> JpaAnnotationAttributes.booleanValue(annotation, "nullable"))
                        .ifPresent(value -> metadata.put("nullable", value));
                column.flatMap(annotation -> JpaAnnotationAttributes.integerValue(annotation, "length"))
                        .ifPresent(value -> metadata.put("length", value));
                column.flatMap(annotation -> JpaAnnotationAttributes.booleanValue(annotation, "unique"))
                        .ifPresent(value -> metadata.put("unique", value));
                com.github.javaparser.ast.Node evidenceNode = column.<com.github.javaparser.ast.Node>map(annotation -> annotation)
                        .orElse(field);
                Evidence evidence = JpaEvidenceFactory.exact(projectRoot, file, evidenceNode,
                        "JPA column " + variable.getNameAsString(), "JPA column metadata", Confidence.EXACT);
                metadata.put("evidencePath", evidence.sourcePath());
                if (evidence.lineStart() != null) {
                    metadata.put("lineStart", evidence.lineStart());
                }
                if (evidence.lineEnd() != null) {
                    metadata.put("lineEnd", evidence.lineEnd());
                }
                columns.add(Map.copyOf(metadata));
            }
        }
        return columns;
    }

    List<Map<String, Object>> relationships(
            ClassOrInterfaceDeclaration type,
            JpaAnnotationNameResolver resolver,
            Path projectRoot,
            Path file
    ) {
        return relationships(type, resolver, projectRoot, file,
                new JpaAttributeReader(null, projectRoot, file, "", new ArrayList<>()));
    }

    /** Feature 517 (plan D6): {@code mappedBy} folds through {@code attributes}; unfoldable is omitted. */
    List<Map<String, Object>> relationships(
            ClassOrInterfaceDeclaration type,
            JpaAnnotationNameResolver resolver,
            Path projectRoot,
            Path file,
            JpaAttributeReader attributes
    ) {
        List<Map<String, Object>> relationships = new ArrayList<>();
        for (FieldDeclaration field : type.getFields()) {
            Optional<AnnotationExpr> relationship = field.getAnnotations().stream().filter(resolver::isRelationship).findFirst();
            if (relationship.isEmpty()) {
                continue;
            }
            AnnotationExpr annotation = relationship.get();
            String annotationType = resolver.resolve(annotation).orElse(annotation.getNameAsString());
            for (VariableDeclarator variable : field.getVariables()) {
                Map<String, Object> metadata = new LinkedHashMap<>();
                metadata.put("annotationType", annotationType);
                metadata.put("fieldName", variable.getNameAsString());
                metadata.put("fieldType", variable.getType().asString());
                JpaAnnotationAttributes.sourceValue(annotation, "targetEntity")
                        .ifPresent(value -> metadata.put("targetEntity", value));
                Optional.ofNullable(attributes.read(annotation, "mappedBy").value())
                        .ifPresent(value -> metadata.put("mappedBy", value));
                metadata.put("collectionLike", isCollectionLike(variable.getType().asString()));
                Evidence evidence = JpaEvidenceFactory.exact(projectRoot, file, annotation,
                        "JPA relationship " + variable.getNameAsString(), "JPA relationship metadata", Confidence.INFERRED);
                metadata.put("evidencePath", evidence.sourcePath());
                if (evidence.lineStart() != null) {
                    metadata.put("lineStart", evidence.lineStart());
                }
                if (evidence.lineEnd() != null) {
                    metadata.put("lineEnd", evidence.lineEnd());
                }
                relationships.add(Map.copyOf(metadata));
            }
        }
        return relationships;
    }

    private boolean isCollectionLike(String type) {
        return type.startsWith("List<") || type.startsWith("Set<") || type.startsWith("Collection<")
                || type.startsWith("Map<") || type.endsWith("[]")
                || type.contains(".List<") || type.contains(".Set<") || type.contains(".Collection<");
    }
}
