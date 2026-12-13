package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

final class SpringLinkTestFixtures {
    private SpringLinkTestFixtures() {
    }

    static LinkContext context(ProjectProfile profile, List<Artifact> artifacts) {
        return new LinkContext(profile, query -> null, artifacts, LinkExtractionScope.PROJECT_WIDE);
    }

    static Artifact javaClass(String fqn) {
        return artifact(ArtifactIds.javaClass(fqn), "java.class", simpleName(fqn), fqn, Map.of());
    }

    /**
     * Feature 201: a {@code java.class} fixture carrying the supertype-qualification fields the resolver
     * reads — {@code interfaces} (DIRECT declared, simple names), {@code superclass} (direct, simple name),
     * {@code imports} (normal/static/wildcard map), {@code packageName}. Mirrors the real
     * {@code JavaDeclarationArtifactFactory} field shapes so fixtures exercise the production qualification.
     */
    static Artifact javaClassWithSupertypes(
            String fqn,
            List<String> interfaces,
            String superclass,
            List<String> normalImports,
            List<String> wildcardImports) {
        int dot = fqn.lastIndexOf('.');
        String packageName = dot < 0 ? "" : fqn.substring(0, dot);
        Map<String, Object> fields = new java.util.LinkedHashMap<>();
        fields.put("interfaces", List.copyOf(interfaces));
        fields.put("superclass", superclass == null ? "" : superclass);
        fields.put("imports", Map.of(
                "normal", List.copyOf(normalImports),
                "static", List.of(),
                "wildcard", List.copyOf(wildcardImports)));
        fields.put("packageName", packageName);
        return artifact(ArtifactIds.javaClass(fqn), "java.class", simpleName(fqn), fqn, fields);
    }

    static Artifact javaMethod(String declaringClass, String methodName, List<String> parameterTypes) {
        String id = ArtifactIds.javaMethod(declaringClass, methodName, parameterTypes);
        String qualifiedName = declaringClass + "#" + methodName + "(" + String.join(",", parameterTypes) + ")";
        return artifact(id, "java.method", methodName, qualifiedName,
                Map.of("containingType", declaringClass, "parameters", List.of()));
    }

    /**
     * Feature 344 — a hand-built {@code spring.endpoint} target with the field shape
     * {@link SpringEndpointArtifactExtractor} stores (id {@code spring.endpoint:<FQCN>#<signature>},
     * {@code urlPatterns} already COMPOSED). Used only where a test needs a pattern the artifact
     * extractor cannot be made to produce from a fixture controller; tests that can derive their
     * endpoints by running the real extractor SHOULD do that instead, so client and server stay
     * agreement-checked rather than both hard-coded.
     */
    static Artifact springEndpoint(String handlerTypeFqn, String handlerSignature, List<String> urlPatterns) {
        String id = "spring.endpoint:" + handlerTypeFqn + "#" + handlerSignature;
        String handlerMethod = handlerSignature.substring(0, handlerSignature.indexOf('('));
        Map<String, Object> fields = new java.util.LinkedHashMap<>();
        fields.put("httpMethods", List.of("GET"));
        fields.put("urlPatterns", List.copyOf(urlPatterns));
        fields.put("classLevelPath", "");
        fields.put("handlerType", handlerTypeFqn);
        fields.put("handlerMethod", handlerMethod);
        return artifact(id, "spring.endpoint", String.join(",", urlPatterns),
                handlerTypeFqn + "#" + handlerSignature, fields);
    }

    static Artifact springBean(String id, String beanName, String targetJavaQualifiedName, Map<String, Object> fields) {
        Map<String, Object> merged = new java.util.LinkedHashMap<>(fields);
        merged.putIfAbsent("beanName", beanName);
        merged.putIfAbsent("aliases", List.of());
        merged.putIfAbsent("targetJavaQualifiedName", targetJavaQualifiedName);
        merged.putIfAbsent("declaringClass", targetJavaQualifiedName.contains("#")
                ? targetJavaQualifiedName.substring(0, targetJavaQualifiedName.indexOf('#'))
                : targetJavaQualifiedName);
        merged.putIfAbsent("beanSourceKind", targetJavaQualifiedName.contains("#") ? "bean_method" : "stereotype_class");
        merged.putIfAbsent("annotationType", "org.springframework.stereotype.Service");
        merged.putIfAbsent("testScope", false);
        merged.putIfAbsent("sourceRoot", "src/main/java");
        return artifact(id, "spring.bean", beanName, targetJavaQualifiedName, merged);
    }

    static Link link(List<Link> links, String sourceId, String targetId, String type) {
        return links.stream()
                .filter(link -> link.sourceId().equals(sourceId))
                .filter(link -> link.targetId().equals(targetId))
                .filter(link -> link.type().equals(type))
                .findFirst()
                .orElseThrow(() -> new AssertionError("Missing link " + sourceId + " -" + type + "-> " + targetId));
    }

    private static Artifact artifact(String id, String kind, String name, String qualifiedName, Map<String, Object> fields) {
        Evidence evidence = new Evidence("test", "src/main/java/com/acme/Fixture.java", 5, 5,
                name, "fixture", Confidence.EXACT);
        return new Artifact(id, kind, "root", name, qualifiedName, "summary " + name,
                id + " " + qualifiedName, "src/main/java/com/acme/Fixture.java", fields,
                kind.startsWith("spring.") ? "spring-beans" : "java-source", "test-generation", List.of(evidence));
    }

    private static String simpleName(String fqn) {
        int dot = fqn.lastIndexOf('.');
        return dot < 0 ? fqn : fqn.substring(dot + 1);
    }
}
