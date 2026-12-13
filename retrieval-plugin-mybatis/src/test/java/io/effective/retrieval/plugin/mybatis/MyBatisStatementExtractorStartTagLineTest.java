package io.effective.retrieval.plugin.mybatis;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 504 (T008, plan D11): the older {@link MyBatisStatementExtractor} path agrees with the
 * registered lineage path. The mapper is cited by its whole start tag {@code [<, tag end]}; a
 * statement starts on its start tag's {@code <} line and ends on its closing line; a one-line
 * statement does not move.
 */
class MyBatisStatementExtractorStartTagLineTest {

    @TempDir
    Path project;

    @Test
    void multiLineMapperAndStatementStartTagsStartOnTheirOpeningLine() throws Exception {
        Path mapper = project.resolve("src/main/resources/com/acme/OrderMapper.xml");
        Files.createDirectories(mapper.getParent());
        Files.writeString(mapper, """
                <?xml version="1.0" encoding="UTF-8"?>
                <mapper
                    namespace="com.acme.OrderMapper">
                  <select
                      id="findOrder"
                      resultType="java.lang.String">
                    SELECT name FROM ACME_ORDERS WHERE id = #{id}
                  </select>
                  <select id="countOrders" resultType="int">SELECT count(*) FROM ACME_ORDERS</select>
                </mapper>
                """, StandardCharsets.UTF_8);

        Map<String, String> cites = new LinkedHashMap<>();
        for (Artifact a : new MyBatisStatementExtractor().extract(project)) {
            var e = a.evidence().getFirst();
            cites.put(a.id(), e.lineStart() + "," + e.lineEnd() + " " + e.precision());
        }

        assertThat(cites).containsExactlyInAnyOrderEntriesOf(Map.of(
                "mybatis.mapper:com.acme.OrderMapper", "2,3 EXACT_RANGE",
                // This path's statement precision is its own (EXACT_RANGE) and unchanged (FR-007); the
                // merge base cited findOrder from its start tag's last line, [6,8].
                "mybatis.statement:com.acme.OrderMapper.findOrder", "4,8 EXACT_RANGE",
                "mybatis.statement:com.acme.OrderMapper.countOrders", "9,9 EXACT_RANGE"));
        assertThat(new MyBatisStatementExtractor().diagnostics(project)).isEmpty();
    }

    @Test
    void multiLineStartTagsUnderTheStandardDoctypeStartOnTheirOpeningLine() throws Exception {
        // T024 fold: the public mapper DOCTYPE (the common real shape) before multi-line start tags.
        MyBatisMapperFixture.at(project).rawMapper("com/acme/InvoiceMapper.xml", """
                <?xml version="1.0" encoding="UTF-8"?>
                <!DOCTYPE mapper
                  PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN"
                  "http://mybatis.org/dtd/mybatis-3-mapper.dtd">
                <mapper
                    namespace="com.acme.InvoiceMapper">
                  <select
                      id="findInvoice">
                    SELECT total FROM ACME_INVOICES WHERE id = #{id}
                  </select>
                </mapper>
                """);

        Map<String, String> cites = new LinkedHashMap<>();
        Map<String, String> snippets = new LinkedHashMap<>();
        for (Artifact a : new MyBatisStatementExtractor().extract(project)) {
            var e = a.evidence().getFirst();
            cites.put(a.id(), e.lineStart() + "," + e.lineEnd() + " " + e.precision());
            snippets.put(a.id(), e.snippet());
        }

        assertThat(cites).containsExactlyInAnyOrderEntriesOf(Map.of(
                "mybatis.mapper:com.acme.InvoiceMapper", "5,6 EXACT_RANGE",
                "mybatis.statement:com.acme.InvoiceMapper.findInvoice", "7,10 EXACT_RANGE"));
        // The statement snippet is the cited lines' text, so it now opens with the start tag's '<'.
        assertThat(snippets.get("mybatis.statement:com.acme.InvoiceMapper.findInvoice")).isEqualTo("""
                <select
                      id="findInvoice">
                    SELECT total FROM ACME_INVOICES WHERE id = #{id}
                  </select>""");
        assertThat(new MyBatisStatementExtractor().diagnostics(project)).isEmpty();
    }
}
