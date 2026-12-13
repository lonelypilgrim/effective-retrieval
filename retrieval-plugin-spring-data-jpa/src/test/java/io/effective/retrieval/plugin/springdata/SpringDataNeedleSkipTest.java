package io.effective.retrieval.plugin.springdata;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.javaparse.ParseService;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SpringDataNeedleSkipTest {

    @Test
    void parseServicePathSkipsFilesWithoutInterfaceNeedles(@TempDir Path project) throws Exception {
        writeJava(project, "Plain.java", "package p; class Plain { void m() {} }");
        writeJava(project, "Hit.java", """
                package p;
                import org.springframework.data.jpa.repository.JpaRepository;
                interface Hit extends JpaRepository<Plain, Long> {}
                """);
        ExtractionContext context = new ExtractionContext(profile(project), query -> null);
        // Feature 484 diff gate r2 (Opus): the first forRun on a run state creates the cache slot. Creating
        // it here through the test factory sizes its budget from a fixed heap, so hasSize(1) below does not
        // depend on how full this test JVM's heap happens to be (FR-005c, FR-005b).
        ParseService.forRun(context.parseRunState(), context.projectProfile(), Optional.empty(),
                Runtime.version().feature(), context.projectProfile().profileHash());

        List<Artifact> artifacts = new SpringDataRepositoryExtractor().extract(project, context);

        assertThat(artifacts).extracting(Artifact::id).containsExactly("springdata.repository:p.Hit");
        Map<?, ?> cache = context.parseRunState().get("java-parse.parse-cache");
        assertThat(cache).hasSize(1);
    }

    private static void writeJava(Path project, String fileName, String source) throws IOException {
        Path file = project.resolve("src/main/java/p").resolve(fileName);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
    }

    private static ProjectProfile profile(Path project) {
        return new ProjectProfile("springdata-test", project, List.of(), List.of(), Map.of(), List.of(),
                Map.of("java", List.of("src/main/java")), "springdata-test-generation");
    }
}
