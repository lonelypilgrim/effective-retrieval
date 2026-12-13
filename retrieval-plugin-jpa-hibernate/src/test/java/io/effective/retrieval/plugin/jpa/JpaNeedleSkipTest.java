package io.effective.retrieval.plugin.jpa;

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

class JpaNeedleSkipTest {

    @Test
    void parseServicePathSkipsFilesWithoutEntityNeedles(@TempDir Path project) throws Exception {
        JpaFixtureProject.writeJava(project, "src/main/java", "p", "Plain.java",
                "package p; class Plain { void m() {} }");
        JpaFixtureProject.writeJava(project, "src/main/java", "p", "Hit.java", """
                package p;
                import jakarta.persistence.Entity;
                @Entity
                class Hit {}
                """);
        ExtractionContext context = new ExtractionContext(JpaFixtureProject.profile(project), query -> null);
        // Feature 484 diff gate r1 (Opus): the cache slot is created by the first forRun on a run state.
        // Creating it here through the test factory sizes its budget from a fixed heap, so the hasSize(1)
        // below does not depend on how full this test JVM's heap happens to be.
        ParseService.forRun(context.parseRunState(), context.projectProfile(), Optional.empty(),
                Runtime.version().feature(), context.projectProfile().profileHash());

        List<Artifact> artifacts = new JpaEntityExtractor().extract(project, context);

        assertThat(artifacts).extracting(Artifact::id).containsExactly("jpa.entity:p.Hit");
        Map<?, ?> cache = context.parseRunState().get("java-parse.parse-cache");
        assertThat(cache).hasSize(1);
    }
}
