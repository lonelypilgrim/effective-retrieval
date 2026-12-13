package io.effective.retrieval.plugin.spring;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.RoleClassificationContext;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class SpringArchitecturalRoleClassifierTest {
    private final SpringArchitecturalRoleClassifier classifier = new SpringArchitecturalRoleClassifier();

    @Test
    void classifiesControllerServiceAndRepositoryBeanMetadata() {
        assertThat(classifier.classify(context(bean("orderController",
                SpringAnnotationNameResolver.REST_CONTROLLER))).role()).isEqualTo(ArchitecturalRole.CONTROLLER);
        assertThat(classifier.classify(context(bean("orderService",
                SpringAnnotationNameResolver.SERVICE))).role()).isEqualTo(ArchitecturalRole.SERVICE);
        assertThat(classifier.classify(context(bean("orderRepository",
                SpringAnnotationNameResolver.REPOSITORY))).role()).isEqualTo(ArchitecturalRole.REPOSITORY);
    }

    @Test
    void returnsNoRoleForUncertainBeans() {
        assertThat(classifier.classify(context(bean("legacyXmlBean", null))).role()).isNull();
        assertThat(classifier.classify(context(bean("componentBean",
                SpringAnnotationNameResolver.COMPONENT))).role()).isNull();
    }

    private RoleClassificationContext context(Artifact artifact) {
        return RoleClassificationContext.forArtifact(new ProjectProfile("default", Path.of("."), List.of(),
                List.of(), Map.of(), List.of(), Map.of(), "gen-1"), artifact, "gen-1");
    }

    private Artifact bean(String name, String annotationType) {
        Map<String, Object> fields = annotationType == null
                ? Map.of("beanName", name)
                : Map.of("beanName", name, "annotationType", annotationType);
        return new Artifact("spring.bean:" + name, "spring.bean", "orders", name, "com.acme." + name,
                "summary", name, "src/Order.java", fields, "spring-beans", "gen-1",
                List.of(new Evidence("spring-beans", "src/Order.java", 1, 2, name, "fixture", Confidence.EXACT)));
    }
}
