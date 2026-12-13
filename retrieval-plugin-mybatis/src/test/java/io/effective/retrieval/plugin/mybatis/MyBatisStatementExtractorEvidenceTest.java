package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class MyBatisStatementExtractorEvidenceTest {
    @Test
    void extractsSupportedStatementsWithElementEvidenceAndForwardIncludeExpansion(@TempDir Path project)
            throws IOException {
        Path mapper = writeMapper(project, """
                <mapper namespace="OrderMapper">
                  <select id="selectOrder">
                    SELECT * FROM <include refid="OrderTable"/> WHERE ID = #{id}
                  </select>
                  <insert id="insertOrder">
                    <![CDATA[ INSERT INTO SALES.ORDERS (ID) VALUES (#{id}) ]]>
                  </insert>
                  <update id="updateOrder">
                    UPDATE SALES.ORDERS SET STATUS = #{status}
                  </update>
                  <delete id="deleteOrder">
                    DELETE FROM SALES.ORDERS WHERE ID = #{id}
                  </delete>
                  <sql id="OrderTable">SALES.ORDERS</sql>
                </mapper>
                """);

        List<Artifact> statements = new MyBatisStatementExtractor().extract(project);

        assertThat(statements).extracting(Artifact::id).containsExactly(
                "mybatis.statement:OrderMapper.selectOrder",
                "mybatis.statement:OrderMapper.insertOrder",
                "mybatis.statement:OrderMapper.updateOrder",
                "mybatis.statement:OrderMapper.deleteOrder",
                "mybatis.mapper:OrderMapper");
        assertThat(statements.get(0).fields())
                .containsEntry("statementKind", "select")
                .containsEntry("namespace", "OrderMapper")
                .containsEntry("statementId", "selectOrder");
        assertThat(String.valueOf(statements.get(0).fields().get("sql"))).contains("FROM SALES.ORDERS");
        assertThat(statements.get(0).evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.sourcePath()).isEqualTo(project.relativize(mapper).toString());
            assertThat(evidence.lineStart()).isEqualTo(2);
            assertThat(evidence.lineEnd()).isEqualTo(4);
            assertThat(evidence.confidence()).isEqualTo(Confidence.EXACT);
        });
    }

    @Test
    void reportsMalformedXmlAndDisablesExternalEntityResolution(@TempDir Path project) throws IOException {
        writeMapper(project, """
                <!DOCTYPE mapper [
                  <!ENTITY xxe SYSTEM "file:///etc/passwd">
                ]>
                <mapper namespace="UnsafeMapper">
                  <select id="unsafe">SELECT * FROM &xxe;</select>
                </mapper>
                """);

        MyBatisStatementExtractor extractor = new MyBatisStatementExtractor();

        assertThat(extractor.extract(project)).isEmpty();
        assertThat(extractor.diagnostics(project)).singleElement().satisfies(diagnostic -> {
            assertThat(diagnostic.code()).isEqualTo("mybatis.xml_parse_failure");
            assertThat(diagnostic.severity().name()).isEqualTo("WARN");
            assertThat(diagnostic.producer()).isEqualTo("mybatis");
            assertThat(diagnostic.sourceLocation()).endsWith("src/main/resources/mappers/OrderMapper.xml");
        });
    }

    @Test
    void ignoresStatementsInsideXmlComments(@TempDir Path project) throws IOException {
        writeMapper(project, """
                <mapper namespace="OrderMapper">
                  <!--
                  <select id="commentedOut">
                    SELECT * FROM OLD_ORDERS
                  </select>
                  -->
                  <select id="active">
                    SELECT * FROM ORDERS
                  </select>
                </mapper>
                """);

        List<Artifact> statements = new MyBatisStatementExtractor().extract(project);

        assertThat(statements).extracting(Artifact::id)
                .containsExactly("mybatis.statement:OrderMapper.active", "mybatis.mapper:OrderMapper");
        assertThat(String.valueOf(statements.getFirst().fields().get("sql"))).contains("FROM ORDERS")
                .doesNotContain("OLD_ORDERS");
    }

    @Test
    void unresolvedIncludesAreReportedThroughExtractorAndLinkerPipeline(@TempDir Path project) throws IOException {
        writeMapper(project, """
                <mapper namespace="OrderMapper">
                  <select id="missingInclude">
                    SELECT * FROM <include refid="MissingTable"/>
                  </select>
                  <select id="crossFileInclude">
                    SELECT * FROM <include refid="other.Table"/>
                  </select>
                  <select id="dynamicInclude">
                    SELECT * FROM <include refid="${tableFragment}"/>
                  </select>
                </mapper>
                """);

        List<Artifact> statements = new MyBatisStatementExtractor().extract(project);
        MyBatisTableLinkExtractor linker = new MyBatisTableLinkExtractor();

        assertThat(linker.extract(statements)).isEmpty();
        assertThat(linker.diagnostics(statements)).extracting(Diagnostic::details)
                .extracting(details -> details.get("reason"))
                .containsExactly("missing_include", "cross_file_include", "dynamic_include");
    }

    @Test
    void dynamicXmlTableAssemblyIsReportedThroughExtractorAndLinkerPipeline(@TempDir Path project) throws IOException {
        writeMapper(project, """
                <mapper namespace="OrderMapper">
                  <select id="conditionalTable">
                    SELECT * FROM <if test="archived">ARCHIVE.</if>ORDERS
                  </select>
                </mapper>
                """);

        List<Artifact> statements = new MyBatisStatementExtractor().extract(project);
        MyBatisTableLinkExtractor linker = new MyBatisTableLinkExtractor();

        // Feature 247 (C-1/H-1): the upstream extractor stamps unsupported_statement_shape because of
        // the <if>, but the link extractor now ignores that stamp and salvages the conditional schema
        // prefix as the qualified ARCHIVE.ORDERS table at HEURISTIC confidence (FR-006a/FR-006d) with
        // NO mybatis.dynamic_sql_unresolved diagnostic.
        assertThat(linker.extract(statements)).singleElement().satisfies(link -> {
            assertThat(link.type()).isEqualTo("reads");
            assertThat(link.targetId())
                    .isEqualTo("db.table:catalog=@missing;schema=u:ARCHIVE;table=u:ORDERS");
            assertThat(link.confidence().name()).isEqualTo("HEURISTIC");
        });
        assertThat(linker.diagnostics(statements)).isEmpty();
    }

    @Test
    void repeatedExtractionReturnsDeterministicStatementIds(@TempDir Path project) throws IOException {
        writeMapper(project, """
                <mapper namespace="OrderMapper">
                  <select id="selectOrder">SELECT * FROM ORDERS</select>
                </mapper>
                """);

        MyBatisStatementExtractor extractor = new MyBatisStatementExtractor();

        assertThat(extractor.extract(project)).extracting(Artifact::id)
                .containsExactlyElementsOf(extractor.extract(project).stream().map(Artifact::id).toList());
    }

    private Path writeMapper(Path project, String xml) throws IOException {
        Path mapper = project.resolve("src/main/resources/mappers/OrderMapper.xml");
        Files.createDirectories(mapper.getParent());
        Files.writeString(mapper, xml);
        return mapper;
    }
}
