package io.effective.retrieval.plugin.spring;

import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.ImportDeclaration;
import com.github.javaparser.ast.expr.AnnotationExpr;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

final class SpringAnnotationNameResolver {
    static final String COMPONENT = "org.springframework.stereotype.Component";
    static final String SERVICE = "org.springframework.stereotype.Service";
    static final String REPOSITORY = "org.springframework.stereotype.Repository";
    static final String CONTROLLER = "org.springframework.stereotype.Controller";
    static final String REST_CONTROLLER = "org.springframework.web.bind.annotation.RestController";
    static final String CONFIGURATION = "org.springframework.context.annotation.Configuration";
    static final String BEAN = "org.springframework.context.annotation.Bean";
    static final String AUTOWIRED = "org.springframework.beans.factory.annotation.Autowired";
    static final String QUALIFIER = "org.springframework.beans.factory.annotation.Qualifier";

    private static final Set<String> SUPPORTED = Set.of(
            COMPONENT, SERVICE, REPOSITORY, CONTROLLER, REST_CONTROLLER, CONFIGURATION, BEAN, AUTOWIRED, QUALIFIER
    );

    private final Map<String, String> explicitImports;
    private final Set<String> wildcardPackages;

    private SpringAnnotationNameResolver(Map<String, String> explicitImports, Set<String> wildcardPackages) {
        this.explicitImports = explicitImports;
        this.wildcardPackages = wildcardPackages;
    }

    static SpringAnnotationNameResolver from(CompilationUnit unit) {
        Map<String, String> explicit = new LinkedHashMap<>();
        Set<String> wildcards = unit.getImports().stream()
                .filter(ImportDeclaration::isAsterisk)
                .map(importDeclaration -> importDeclaration.getNameAsString())
                .filter(SpringAnnotationNameResolver::isSpringPackage)
                .collect(Collectors.toCollection(java.util.LinkedHashSet::new));
        for (ImportDeclaration importDeclaration : unit.getImports()) {
            if (!importDeclaration.isAsterisk() && !importDeclaration.isStatic()) {
                String qualifiedName = importDeclaration.getNameAsString();
                if (SUPPORTED.contains(qualifiedName)) {
                    explicit.put(simpleName(qualifiedName), qualifiedName);
                }
            }
        }
        return new SpringAnnotationNameResolver(explicit, wildcards);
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
        for (String packageName : wildcardPackages) {
            String candidate = packageName + "." + name;
            if (SUPPORTED.contains(candidate)) {
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }

    boolean isStereotype(AnnotationExpr annotation) {
        return resolve(annotation).filter(SpringAnnotationNameResolver::isStereotype).isPresent();
    }

    boolean isConfiguration(AnnotationExpr annotation) {
        return resolve(annotation).filter(CONFIGURATION::equals).isPresent();
    }

    boolean isBean(AnnotationExpr annotation) {
        return resolve(annotation).filter(BEAN::equals).isPresent();
    }

    boolean isAutowired(AnnotationExpr annotation) {
        return resolve(annotation).filter(AUTOWIRED::equals).isPresent();
    }

    boolean isQualifier(AnnotationExpr annotation) {
        return resolve(annotation).filter(QUALIFIER::equals).isPresent();
    }

    private static boolean isStereotype(String qualifiedName) {
        return COMPONENT.equals(qualifiedName)
                || SERVICE.equals(qualifiedName)
                || REPOSITORY.equals(qualifiedName)
                || CONTROLLER.equals(qualifiedName)
                || REST_CONTROLLER.equals(qualifiedName)
                || CONFIGURATION.equals(qualifiedName);
    }

    private static boolean isSpringPackage(String packageName) {
        return packageName.startsWith("org.springframework.");
    }

    private static String simpleName(String qualifiedName) {
        int dot = qualifiedName.lastIndexOf('.');
        return dot < 0 ? qualifiedName : qualifiedName.substring(dot + 1);
    }
}
