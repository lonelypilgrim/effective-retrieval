package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

class MyBatisUnsafeXmlDiagnosticTest {
    @Test
    void unsafeExternalInternalAndParameterEntitiesEmitStableDiagnosticsWithoutArtifacts(@TempDir Path project)
            throws Exception {
        MyBatisMapperFixture fixture = MyBatisMapperFixture.at(project);
        fixture.rawMapper("mappers/ExternalEntityMapper.xml", """
                <!DOCTYPE mapper [
                  <!ENTITY xxe SYSTEM "file:///etc/passwd">
                ]>
                <mapper namespace="sample.ExternalEntityMapper">
                  <select id="unsafeExternal">SELECT * FROM &xxe;</select>
                </mapper>
                """);
        fixture.rawMapper("mappers/InternalEntityMapper.xml", """
                <!DOCTYPE mapper [
                  <!ENTITY tableName "ORDERS">
                ]>
                <mapper namespace="sample.InternalEntityMapper">
                  <select id="unsafeInternal">SELECT * FROM &tableName;</select>
                </mapper>
                """);
        fixture.rawMapper("mappers/MalformedMapper.xml", """
                <mapper namespace="sample.MalformedMapper">
                  <select id="malformed">SELECT * FROM ORDERS
                """);
        fixture.rawMapper("mappers/NonStandardExternalDtdMapper.xml", """
                <!DOCTYPE mapper SYSTEM "file:///etc/passwd">
                <mapper namespace="sample.NonStandardExternalDtdMapper">
                  <select id="unsafeExternalDtd">SELECT * FROM ORDERS</select>
                </mapper>
                """);
        fixture.rawMapper("mappers/ParameterEntityMapper.xml", """
                <!DOCTYPE mapper [
                  <!ENTITY % param SYSTEM "file:///etc/passwd">
                  %param;
                ]>
                <mapper namespace="sample.ParameterEntityMapper">
                  <select id="unsafeParameter">SELECT * FROM ORDERS</select>
                </mapper>
                """);

        MyBatisStatementExtractor extractor = new MyBatisStatementExtractor();

        assertThat(extractor.extract(project)).isEmpty();
        List<Diagnostic> diagnostics = extractor.diagnostics(project);
        assertThat(diagnostics).extracting(Diagnostic::code).containsExactly(
                "mybatis.xml_parse_failure",
                "mybatis.xml_parse_failure",
                "mybatis.xml_parse_failure",
                "mybatis.xml_parse_failure",
                "mybatis.xml_parse_failure");
        assertThat(diagnostics).extracting(diagnostic -> diagnostic.details().get("reason"))
                .containsExactly("unsafe_doctype", "unsafe_doctype", "xml_parse_failure", "unsafe_doctype",
                        "unsafe_doctype");
        assertThat(diagnostics).allSatisfy(diagnostic -> {
            assertThat(diagnostic.producer()).isEqualTo("mybatis");
            assertThat(diagnostic.severity().name()).isEqualTo("WARN");
            assertThat(diagnostic.details()).containsEntry("targetEmitted", false);
            assertThat(diagnostic.details()).containsKey("sourcePath");
            assertThat(diagnostic.evidence()).singleElement().satisfies(evidence -> {
                assertThat(evidence.sourcePath()).isEqualTo(diagnostic.sourceLocation());
                assertThat(evidence.lineEnd()).isEqualTo(evidence.lineStart());
            });
        });
        assertThat(diagnostics).extracting(Diagnostic::sourceLocation).containsExactly(
                "src/main/resources/mappers/ExternalEntityMapper.xml",
                "src/main/resources/mappers/InternalEntityMapper.xml",
                "src/main/resources/mappers/MalformedMapper.xml",
                "src/main/resources/mappers/NonStandardExternalDtdMapper.xml",
                "src/main/resources/mappers/ParameterEntityMapper.xml");
        assertThat(diagnostics).extracting(diagnostic -> diagnostic.evidence().getFirst().lineStart())
                .containsExactly(1, 1, 3, 1, 1);
        // Feature 338: all five failures WERE localised — four to the DOCTYPE declaration's own line,
        // one to the line SAX reported. Note the first, second, fourth and fifth are line 1 and are
        // still EXACT_LINE: a located line 1 is not the same fact as a placeholder line 1, which is
        // exactly the distinction the precision member carries.
        assertThat(diagnostics).extracting(diagnostic -> diagnostic.evidence().getFirst().precision())
                .containsExactly(EvidencePrecision.EXACT_LINE, EvidencePrecision.EXACT_LINE,
                        EvidencePrecision.EXACT_LINE, EvidencePrecision.EXACT_LINE,
                        EvidencePrecision.EXACT_LINE);
        assertThat(diagnostics).extracting(diagnostic -> diagnostic.evidence().getFirst().snippet())
                .containsExactly(
                        "<!DOCTYPE mapper [",
                        "<!DOCTYPE mapper [",
                        "",
                        "<!DOCTYPE mapper SYSTEM \"file:///etc/passwd\">",
                        "<!DOCTYPE mapper [");
    }
}
