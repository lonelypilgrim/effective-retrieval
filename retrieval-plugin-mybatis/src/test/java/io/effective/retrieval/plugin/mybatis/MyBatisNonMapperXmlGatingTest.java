package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 104 US3: the MyBatis plugin must classify non-mapper XML (Hibernate HBM, Liquibase) as "not
 * applicable" — no artifact, no {@code mybatis.xml_parse_failure} WARN — via a cheap mapper-signature
 * pre-check, while reserving the WARN for files that DO present as mappers but fail to parse.
 */
class MyBatisNonMapperXmlGatingTest {

    /** Scenario A + B (SC-005): HBM and Liquibase XML produce no artifact and no parse-failure WARN. */
    @Test
    void hibernateAndLiquibaseXmlAreIgnoredWithoutWarnNoise(@TempDir Path project) throws Exception {
        MyBatisMapperFixture fixture = MyBatisMapperFixture.at(project);
        fixture.mapperWithStandardDoctype("mappers/OrderMapper.xml", "sample.OrderMapper",
                "  <select id=\"findById\">SELECT * FROM ORDERS WHERE id = #{id}</select>");
        fixture.rawMapper("mappers/Order.hbm.xml", """
                <!DOCTYPE hibernate-mapping PUBLIC "-//Hibernate/Hibernate Mapping DTD 3.0//EN"
                  "http://www.hibernate.org/dtd/hibernate-mapping-3.0.dtd">
                <hibernate-mapping>
                  <class name="sample.Order" table="ORDERS">
                    <id name="id" column="ID"/>
                  </class>
                </hibernate-mapping>
                """);
        fixture.rawMapper("changelog/db.changelog.xml", """
                <databaseChangeLog xmlns="http://www.liquibase.org/xml/ns/dbchangelog">
                  <changeSet id="1" author="dev">
                    <createTable tableName="ORDERS">
                      <column name="id" type="int"/>
                    </createTable>
                  </changeSet>
                </databaseChangeLog>
                """);

        MyBatisStatementExtractor extractor = new MyBatisStatementExtractor();

        List<Artifact> artifacts = extractor.extract(project);
        // The genuine mapper still produces its statement + aggregate mapper artifacts; HBM/Liquibase none.
        assertThat(artifacts).extracting(Artifact::id)
                .containsExactlyInAnyOrder("mybatis.statement:sample.OrderMapper.findById",
                        "mybatis.mapper:sample.OrderMapper");
        assertThat(artifacts).noneMatch(a -> a.id().contains("unknown.Mapper"));

        List<Diagnostic> diagnostics = extractor.diagnostics(project);
        assertThat(diagnostics).extracting(Diagnostic::code).doesNotContain("mybatis.xml_parse_failure");
    }

    /** PC6 / FR-011: a DOCTYPE-less mapper (signature = {@code <mapper>} root) still indexes normally. */
    @Test
    void doctypeLessMapperStillIndexes(@TempDir Path project) throws Exception {
        MyBatisMapperFixture fixture = MyBatisMapperFixture.at(project);
        fixture.mapper("mappers/PlainMapper.xml", "sample.PlainMapper",
                "  <select id=\"all\">SELECT * FROM ITEMS</select>");

        List<Artifact> artifacts = new MyBatisStatementExtractor().extract(project);

        assertThat(artifacts).extracting(Artifact::id)
                .contains("mybatis.statement:sample.PlainMapper.all", "mybatis.mapper:sample.PlainMapper");
    }

    /** Scenario C (US3.3): a signature-bearing but malformed mapper STILL emits exactly one WARN. */
    @Test
    void signatureBearingMalformedMapperStillWarns(@TempDir Path project) throws Exception {
        MyBatisMapperFixture fixture = MyBatisMapperFixture.at(project);
        // Carries the <mapper> signature but is malformed (unclosed select) → real mapper failure.
        fixture.rawMapper("mappers/BrokenMapper.xml", """
                <mapper namespace="sample.BrokenMapper">
                  <select id="broken">SELECT * FROM ORDERS
                """);

        List<Diagnostic> diagnostics = new MyBatisStatementExtractor().diagnostics(project);

        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly("mybatis.xml_parse_failure");
        assertThat(diagnostics).singleElement().satisfies(d ->
                assertThat(d.details().get("reason")).isEqualTo("xml_parse_failure"));
    }

    /** Scenario D (US3.4): a signature-bearing file with an unsafe DOCTYPE still emits the unsafe WARN. */
    @Test
    void signatureBearingUnsafeDoctypeStillWarns(@TempDir Path project) throws Exception {
        MyBatisMapperFixture fixture = MyBatisMapperFixture.at(project);
        fixture.unsafeExternalEntityMapper("mappers/UnsafeMapper.xml");

        List<Diagnostic> diagnostics = new MyBatisStatementExtractor().diagnostics(project);

        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly("mybatis.xml_parse_failure");
        assertThat(diagnostics).singleElement().satisfies(d ->
                assertThat(d.details().get("reason")).isEqualTo("unsafe_doctype"));
    }
}
