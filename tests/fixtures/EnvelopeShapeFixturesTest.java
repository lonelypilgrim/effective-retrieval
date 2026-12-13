package fixtures;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class EnvelopeShapeFixturesTest {
    @TempDir
    Path projectRoot;

    @Test
    void writesDeterministicSyntheticProjectForAllActiveShapeFamilies() throws Exception {
        EnvelopeShapeFixtures.SyntheticProject fixture = EnvelopeShapeFixtures.writeSyntheticProject(projectRoot);

        assertThat(fixture.projectRoot()).isEqualTo(projectRoot);
        assertThat(fixture.expectedArtifactKinds()).containsExactlyInAnyOrder(
                "java.class", "java.method", "spring.bean", "jpa.entity", "mybatis.statement", "db.table");
        assertThat(fixture.expectedLinkTypes()).containsExactlyInAnyOrder(
                "calls", "configured_as", "injects", "maps_to", "reads", "writes");
        assertThat(fixture.truncationTool()).isEqualTo("search_artifacts");
        assertThat(fixture.cursorTool()).isEqualTo("search_artifacts");
        assertThat(fixture.generatedJavaClassCount()).isGreaterThanOrEqualTo(64);

        assertThat(Files.readString(projectRoot.resolve("pom.xml")))
                .contains("<artifactId>envelope-shape-fixture</artifactId>");
        assertThat(projectRoot.resolve("src/main/java/org/synthetic/trial/TrialRoute.java")).exists();
        assertThat(projectRoot.resolve("src/main/java/org/synthetic/trial/TrialService.java")).exists();
        assertThat(projectRoot.resolve("src/main/java/org/synthetic/trial/TrialRepository.java")).exists();
        assertThat(projectRoot.resolve("src/main/java/org/synthetic/trial/TrialEntity.java")).exists();
        assertThat(Files.readString(projectRoot.resolve("src/main/resources/applicationContext.xml")))
                .contains("trialService");
        assertThat(Files.readString(projectRoot.resolve("src/main/resources/mappers/TrialMapper.xml")))
                .contains("SELECT * FROM SYNTHETIC_SCHEMA.TRIAL_RECORD");
        assertThat(Files.readString(projectRoot.resolve("db/schema.sql")))
                .contains("CREATE TABLE SYNTHETIC_SCHEMA.TRIAL_RECORD");
        assertThat(Files.list(projectRoot.resolve("src/main/java/org/synthetic/trial/generated")).count())
                .isEqualTo(fixture.generatedJavaClassCount());
    }
}
