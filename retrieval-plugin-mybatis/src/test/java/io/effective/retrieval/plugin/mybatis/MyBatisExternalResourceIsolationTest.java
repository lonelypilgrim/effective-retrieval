package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class MyBatisExternalResourceIsolationTest {
    @Test
    void acceptedDoctypeMapperDoesNotReadExternalDtdContent(@TempDir Path project) throws Exception {
        Files.writeString(project.resolve("mybatis-3-mapper.dtd"),
                "<!ELEMENT mapper ANY>\n<!ELEMENT select ANY>\n<!ATTLIST mapper namespace CDATA #IMPLIED>\n"
                        + "<!ATTLIST select id CDATA #IMPLIED>\n<!-- SECRET_EXTERNAL_CONTENT -->\n");
        MyBatisMapperFixture.at(project).rawMapper("mappers/SampleMapper.xml", """
                <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN" "http://mybatis.org/dtd/mybatis-3-mapper.dtd">
                <mapper namespace="sample.SampleMapper">
                  <select id="findOrder">SELECT * FROM ORDERS</select>
                </mapper>
                """);

        List<Artifact> statements = new MyBatisStatementExtractor().extract(project).stream()
                .filter(artifact -> "mybatis.statement".equals(artifact.kind())).toList();

        assertThat(statements).hasSize(1);
        Artifact statement = statements.getFirst();
        assertThat(statement.id()).isEqualTo("mybatis.statement:sample.SampleMapper.findOrder");
        assertThat(statement.searchableText()).doesNotContain("SECRET_EXTERNAL_CONTENT");
        assertThat(statement.fields()).containsEntry("sql", "SELECT * FROM ORDERS");
        assertThat(statement.fields()).doesNotContainValue("SECRET_EXTERNAL_CONTENT");
        assertThat(statement.evidence()).allSatisfy(evidence ->
                assertThat(evidence.snippet()).doesNotContain("SECRET_EXTERNAL_CONTENT"));
        assertThat(new MyBatisStatementExtractor().diagnostics(project)).isEmpty();
    }

    @Test
    void missingRelativeProjectRootDoesNotProbeParentDirectories() throws Exception {
        Path probedRoot = Path.of("target/parent-probe-fixture-" + UUID.randomUUID());
        Path mapper = probedRoot.resolve("src/main/resources/mappers/ProbeMapper.xml");
        try {
            Files.createDirectories(mapper.getParent());
            Files.writeString(mapper, """
                    <mapper namespace="sample.ProbeMapper">
                      <select id="probe">SELECT * FROM SHOULD_NOT_BE_INDEXED</select>
                    </mapper>
                    """);

            String checkoutDirectory = Path.of("").toAbsolutePath().normalize().getFileName().toString();
            Path missingRootThatPreviouslyProbedParent = Path.of(checkoutDirectory).resolve(probedRoot);

            assertThat(new MyBatisStatementExtractor().extract(missingRootThatPreviouslyProbedParent)).isEmpty();
            assertThat(new MyBatisStatementExtractor().diagnostics(missingRootThatPreviouslyProbedParent)).isEmpty();
        } finally {
            deleteRecursively(probedRoot);
        }
    }

    private void deleteRecursively(Path root) throws IOException {
        if (!Files.exists(root)) {
            return;
        }
        try (var stream = Files.walk(root)) {
            for (Path path : stream.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }
}
