package io.effective.retrieval.plugin.mybatis;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.plugin.sdk.FileSelector;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Feature 098 — the mybatis walk honors the project-wide file selector (FR-002/FR-003). */
class MyBatisStatementExtractorFileSelectionTest {

    @TempDir
    Path projectRoot;

    private static final String MAPPER = "<!DOCTYPE mapper PUBLIC \"-//mybatis.org//DTD Mapper 3.0//EN\""
            + " \"http://mybatis.org/dtd/mybatis-3-mapper.dtd\">\n"
            + "<mapper namespace=\"com.acme.M\"><select id=\"find\" resultType=\"map\">SELECT 1</select></mapper>\n";

    @Test
    void excludedMapperYieldsNoArtifact() throws IOException {
        write("src/main/resources/KeepMapper.xml", MAPPER);
        write("src/main/resources/excluded/DropMapper.xml", MAPPER);

        List<Artifact> artifacts = new MyBatisStatementExtractor().extract(projectRoot, null,
                FileSelector.of(List.of(), List.of("**/excluded/**"))::accepts);

        assertThat(artifacts).isNotEmpty();
        assertThat(artifacts).extracting(Artifact::sourceLocation)
                .noneMatch(path -> path.replace('\\', '/').contains("excluded/"));
    }

    private void write(String relative, String content) throws IOException {
        Path file = projectRoot.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }
}
