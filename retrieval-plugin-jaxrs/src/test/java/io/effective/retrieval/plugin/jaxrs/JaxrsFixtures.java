package io.effective.retrieval.plugin.jaxrs;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.ProjectProfile;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

/** Feature 350 — shared test fixtures for the link extractors and registration tests. */
final class JaxrsFixtures {

    private JaxrsFixtures() {
    }

    static ProjectProfile profile(Path projectRoot) {
        return new ProjectProfile("test", projectRoot, List.of(), List.of(), Map.of(), List.of(),
                Map.of(), "gen-1");
    }

    static Artifact endpoint(String handlerType, String signature, String urlPattern) {
        return endpoint(handlerType, signature, urlPattern, "class");
    }

    static Artifact endpoint(String handlerType, String signature, String urlPattern,
            String rootDeclaration) {
        String id = "jaxrs.endpoint:" + handlerType + "#" + signature;
        return new Artifact(id, "jaxrs.endpoint", "root", urlPattern, handlerType + "#" + signature,
                "JAX-RS endpoint", id, "src/main/java/R.java",
                Map.of("urlPatterns", List.of(urlPattern), "httpMethods", List.of("GET"),
                        "handlerType", handlerType, "handlerMethod", signature,
                        "rootDeclaration", rootDeclaration),
                "jaxrs", "gen-1",
                List.of(new Evidence("jaxrs", "src/main/java/R.java", 3, 5, "",
                        "JAX-RS designator method", Confidence.EXACT, EvidencePrecision.EXACT_RANGE)));
    }

    static Artifact javaMethod(String declaringType, String signature) {
        String id = "java.method:" + declaringType + "#" + signature;
        return new Artifact(id, "java.method", "root", signature, declaringType + "#" + signature,
                "Java method", id, "src/main/java/R.java", Map.of(), "java-source", "gen-1",
                List.of(new Evidence("java-source", "src/main/java/R.java", 3, 5, "",
                        "method", Confidence.EXACT, EvidencePrecision.EXACT_RANGE)));
    }

    static Artifact application(String applicationType, String prefix) {
        int lastDot = applicationType.lastIndexOf('.');
        String pkg = lastDot < 0 ? "" : applicationType.substring(0, lastDot);
        String id = "jaxrs.application:" + applicationType;
        return new Artifact(id, "jaxrs.application", "root", prefix, applicationType,
                "JAX-RS application", id, "src/main/java/Api.java",
                Map.of("applicationPath", prefix, "applicationType", applicationType,
                        "applicationPackage", pkg),
                "jaxrs", "gen-1",
                List.of(new Evidence("jaxrs", "src/main/java/Api.java", 2, 2, "",
                        "JAX-RS @ApplicationPath declaration", Confidence.EXACT,
                        EvidencePrecision.EXACT_RANGE)));
    }
}
