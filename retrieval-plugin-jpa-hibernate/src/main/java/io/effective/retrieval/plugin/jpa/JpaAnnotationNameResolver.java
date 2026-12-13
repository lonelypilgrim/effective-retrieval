package io.effective.retrieval.plugin.jpa;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.body.AnnotationDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

final class JpaAnnotationNameResolver {
    static final String JAVAX_ENTITY = "javax.persistence.Entity";
    static final String JAKARTA_ENTITY = "jakarta.persistence.Entity";
    static final String JAVAX_TABLE = "javax.persistence.Table";
    static final String JAKARTA_TABLE = "jakarta.persistence.Table";
    static final String JAVAX_ID = "javax.persistence.Id";
    static final String JAKARTA_ID = "jakarta.persistence.Id";
    static final String JAVAX_COLUMN = "javax.persistence.Column";
    static final String JAKARTA_COLUMN = "jakarta.persistence.Column";
    static final String JAVAX_MAPPED_SUPERCLASS = "javax.persistence.MappedSuperclass";
    static final String JAKARTA_MAPPED_SUPERCLASS = "jakarta.persistence.MappedSuperclass";
    static final String JAVAX_EMBEDDABLE = "javax.persistence.Embeddable";
    static final String JAKARTA_EMBEDDABLE = "jakarta.persistence.Embeddable";

    private static final Set<String> RELATIONSHIPS = Set.of(
            "javax.persistence.ManyToOne",
            "javax.persistence.OneToMany",
            "javax.persistence.OneToOne",
            "javax.persistence.ManyToMany",
            "jakarta.persistence.ManyToOne",
            "jakarta.persistence.OneToMany",
            "jakarta.persistence.OneToOne",
            "jakarta.persistence.ManyToMany"
    );

    private static final Set<String> SUPPORTED = Set.of(
            JAVAX_ENTITY,
            JAKARTA_ENTITY,
            JAVAX_TABLE,
            JAKARTA_TABLE,
            JAVAX_ID,
            JAKARTA_ID,
            JAVAX_COLUMN,
            JAKARTA_COLUMN,
            JAVAX_MAPPED_SUPERCLASS,
            JAKARTA_MAPPED_SUPERCLASS,
            JAVAX_EMBEDDABLE,
            JAKARTA_EMBEDDABLE,
            "javax.persistence.ManyToOne",
            "javax.persistence.OneToMany",
            "javax.persistence.OneToOne",
            "javax.persistence.ManyToMany",
            "jakarta.persistence.ManyToOne",
            "jakarta.persistence.OneToMany",
            "jakarta.persistence.OneToOne",
            "jakarta.persistence.ManyToMany"
    );

    private final Map<String, String> explicitImports;
    private final Set<String> wildcardPackages;
    private final Set<String> localAnnotationNames;

    private JpaAnnotationNameResolver(
            Map<String, String> explicitImports,
            Set<String> wildcardPackages,
            Set<String> localAnnotationNames
    ) {
        this.explicitImports = explicitImports;
        this.wildcardPackages = wildcardPackages;
        this.localAnnotationNames = localAnnotationNames;
    }

    static JpaAnnotationNameResolver from(CompilationUnit unit) {
        Map<String, String> explicit = new LinkedHashMap<>();
        Set<String> wildcards = unit.getImports().stream()
                .filter(ImportDeclaration::isAsterisk)
                .filter(importDeclaration -> !importDeclaration.isStatic())
                .map(importDeclaration -> importDeclaration.getNameAsString())
                .filter(JpaAnnotationNameResolver::isSupportedWildcardPackage)
                .collect(Collectors.toCollection(java.util.LinkedHashSet::new));
        for (ImportDeclaration importDeclaration : unit.getImports()) {
            if (!importDeclaration.isAsterisk() && !importDeclaration.isStatic()) {
                String qualifiedName = importDeclaration.getNameAsString();
                if (SUPPORTED.contains(qualifiedName)) {
                    explicit.put(simpleName(qualifiedName), qualifiedName);
                }
            }
        }
        Set<String> localAnnotations = unit.findAll(AnnotationDeclaration.class).stream()
                .map(AnnotationDeclaration::getNameAsString)
                .collect(Collectors.toCollection(java.util.LinkedHashSet::new));
        return new JpaAnnotationNameResolver(explicit, wildcards, localAnnotations);
    }

    Optional<String> resolve(AnnotationExpr annotation) {
        String name = annotation.getNameAsString();
        if (SUPPORTED.contains(name)) {
            return Optional.of(name);
        }
        if (name.contains(".")) {
            return Optional.empty();
        }
        String imported = explicitImports.get(name);
        if (imported != null) {
            return Optional.of(imported);
        }
        if (localAnnotationNames.contains(name)) {
            return Optional.empty();
        }
        for (String packageName : wildcardPackages) {
            String candidate = packageName + "." + name;
            if (SUPPORTED.contains(candidate)) {
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }

    boolean isEntity(AnnotationExpr annotation) {
        return resolve(annotation).filter(name -> JAVAX_ENTITY.equals(name) || JAKARTA_ENTITY.equals(name)).isPresent();
    }

    boolean isTable(AnnotationExpr annotation) {
        return resolve(annotation).filter(name -> JAVAX_TABLE.equals(name) || JAKARTA_TABLE.equals(name)).isPresent();
    }

    boolean isId(AnnotationExpr annotation) {
        return resolve(annotation).filter(name -> JAVAX_ID.equals(name) || JAKARTA_ID.equals(name)).isPresent();
    }

    boolean isColumn(AnnotationExpr annotation) {
        return resolve(annotation).filter(name -> JAVAX_COLUMN.equals(name) || JAKARTA_COLUMN.equals(name)).isPresent();
    }

    boolean isMappedSuperclass(AnnotationExpr annotation) {
        return resolve(annotation)
                .filter(name -> JAVAX_MAPPED_SUPERCLASS.equals(name) || JAKARTA_MAPPED_SUPERCLASS.equals(name))
                .isPresent();
    }

    boolean isEmbeddable(AnnotationExpr annotation) {
        return resolve(annotation)
                .filter(name -> JAVAX_EMBEDDABLE.equals(name) || JAKARTA_EMBEDDABLE.equals(name))
                .isPresent();
    }

    boolean isRelationship(AnnotationExpr annotation) {
        return resolve(annotation).filter(RELATIONSHIPS::contains).isPresent();
    }

    boolean isJpaLikeSimpleName(AnnotationExpr annotation) {
        return SUPPORTED.stream().map(JpaAnnotationNameResolver::simpleName).anyMatch(annotation.getName().getIdentifier()::equals);
    }

    private static boolean isSupportedWildcardPackage(String packageName) {
        return "javax.persistence".equals(packageName) || "jakarta.persistence".equals(packageName);
    }

    private static String simpleName(String qualifiedName) {
        int dot = qualifiedName.lastIndexOf('.');
        return dot < 0 ? qualifiedName : qualifiedName.substring(dot + 1);
    }
}
