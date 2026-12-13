package io.effective.retrieval.plugin.spring;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.javaparse.ParseService;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SpringBeanNeedleSkipTest {

    @Test
    void parseServicePathSkipsFilesWithoutStereotypeNeedles(@TempDir Path project) throws Exception {
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "p", "Plain.java",
                "package p; class Plain { void m() {} }");
        SpringAnnotationTestFixtures.writeJava(project, "src/main/java", "p", "Hit.java", """
                package p;
                import org.springframework.stereotype.Service;
                @Service
                class Hit {}
                """);
        ExtractionContext context = new ExtractionContext(SpringAnnotationTestFixtures.profile(project),
                query -> null);
        // Feature 484 diff gate r2 (Opus): the first forRun on a run state creates the cache slot. Creating
        // it here through the test factory sizes its budget from a fixed heap, so hasSize(1) below does not
        // depend on how full this test JVM's heap happens to be (FR-005c, FR-005b).
        ParseService.forRun(context.parseRunState(), context.projectProfile(), Optional.empty(),
                Runtime.version().feature(), context.projectProfile().profileHash());

        List<Artifact> artifacts = new SpringBeanArtifactExtractor().extract(project, context);

        assertThat(artifacts).extracting(Artifact::id).containsExactly("spring.bean:hit");
        Map<?, ?> cache = context.parseRunState().get("java-parse.parse-cache");
        assertThat(cache).hasSize(1);
    }
}
