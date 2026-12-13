package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.IndexingAbort;
import io.effective.retrieval.core.api.plugin.sdk.FileSelector;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MyBatisXmlIntakeTest {
    @TempDir Path project;

    @Test
    void admitsOfficialHttpsMapperDtdWithoutExternalLookup() throws Exception {
        Path root = Files.createDirectories(project.resolve("src/main/resources"));
        Files.writeString(root.resolve("Reference.xml"), """
                <!DOCTYPE mapper
                    PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN"
                    "https://mybatis.org/dtd/mybatis-3-mapper.dtd">
                <mapper namespace="demo.Reference">
                  <select id="find">SELECT * FROM reference_table</select>
                </mapper>
                """);
        var context = new ExtractionContext(null, query -> { throw new AssertionError("Intake needs no artifact lookup"); });
        var inputs = MyBatisXmlInputs.read(project, context);

        assertThat(inputs.declarations()).singleElement().satisfies(declaration -> {
            assertThat(declaration.id()).isEqualTo("mybatis.statement:demo.Reference.find");
            assertThat(declaration.origin().path()).isEqualTo("src/main/resources/Reference.xml");
        });
        assertThat(context.diagnostics()).isEmpty();
    }

    @Test
    void readsDeclaredEncodingAndSkipsCamelNonMapperBesideHealthyMapper() throws IOException {
        write("Camel.xml", """
                <?xml version="1.0" encoding="ISO-8859-1"?>
                <!DOCTYPE foo [<!ELEMENT foo (#PCDATA)>]>
                <foo>Grüße aus Köln</foo>
                """, StandardCharsets.ISO_8859_1);
        write("EncodedMapper.xml", """
                <?xml version="1.0" encoding="ISO-8859-1"?>
                <mapper namespace="demo.EncodedMapper">
                  <select id="one">
                    SELECT 'café' FROM orders
                  </select>
                </mapper>
                """, StandardCharsets.ISO_8859_1);
        write("Utf16.xml", """
                <?xml version="1.0" encoding="UTF-16"?>
                <mapper namespace="demo.Utf16"><select id="two">SELECT 2</select></mapper>
                """, StandardCharsets.UTF_16);
        ExtractionContext context = new ExtractionContext(null, null);
        var inputs = MyBatisXmlInputs.read(project, context);
        assertThat(inputs.declarations()).extracting(MyBatisAnalysis.Declaration::id).containsExactly(
                "mybatis.statement:demo.EncodedMapper.one", "mybatis.statement:demo.Utf16.two");
        assertThat(inputs.mappers()).extracting(MyBatisAnalysis.Mapper::namespace)
                .containsExactly("demo.EncodedMapper", "demo.Utf16");
        var statement = inputs.declarations().getFirst();
        assertThat(statement.sourceSql()).contains("SELECT 'café' FROM orders");
        assertThat(statement.origin().path()).isEqualTo("src/main/resources/EncodedMapper.xml");
        assertThat(statement.origin().startLine()).isEqualTo(3);
        assertThat(statement.origin().endLine()).isEqualTo(5);
        assertThat(context.diagnostics()).isEmpty();
    }

    @Test
    void diagnosesUnknownRootAndUnsafeMapperLocallyWithoutLeakingContents() throws IOException {
        write("Malformed.xml", "<?xml version=\"1.0\"?><", StandardCharsets.UTF_8);
        write("Unsafe.xml", """
                <!DOCTYPE mapper [<!ENTITY external SYSTEM "file:///private/never-read">]>
                <mapper namespace="demo.Unsafe"><select id="bad">SELECT &external;</select></mapper>
                """, StandardCharsets.UTF_8);
        write("Safe.xml", """
                <!DOCTYPE mapper PUBLIC "-//mybatis.org//DTD Mapper 3.0//EN"
                        "http://mybatis.org/dtd/mybatis-3-mapper.dtd">
                <mapper namespace="demo.Safe"><select id="good">SELECT &lt; 2</select></mapper>
                """, StandardCharsets.UTF_8);
        ExtractionContext context = new ExtractionContext(null, null);
        var inputs = MyBatisXmlInputs.read(project, context);
        assertThat(inputs.declarations()).extracting(MyBatisAnalysis.Declaration::id)
                .containsExactly("mybatis.statement:demo.Safe.good");
        assertThat(inputs.declarations().getFirst().sourceSql()).isEqualTo("SELECT < 2");
        assertThat(context.diagnostics()).extracting(Diagnostic::code)
                .containsExactly("mybatis.xml_parse_failure", "mybatis.xml_parse_failure");
        assertThat(context.diagnostics()).extracting(Diagnostic::sourceLocation)
                .containsExactly("src/main/resources/Malformed.xml", "src/main/resources/Unsafe.xml");
        assertThat(context.diagnostics()).extracting(d -> d.details().get("reason"))
                .containsExactly("xml_parse_failure", "unsafe_doctype");
        assertThat(context.diagnostics()).allSatisfy(d -> {
            assertThat(d.details()).containsEntry("targetEmitted", false);
            assertThat(d.toString()).doesNotContain("/private/never-read", "<!ENTITY");
            assertThat(d.evidence()).singleElement().satisfies(evidence -> {
                assertThat(evidence.sourcePath()).isEqualTo(d.sourceLocation());
                assertThat(evidence.precision()).isEqualTo(EvidencePrecision.EXACT_LINE);
                assertThat(evidence.lineStart()).isEqualTo(1);
            });
        });
    }

    @Test
    void doesNotReadExcludedOversizeOrNonRegularCandidates() throws IOException {
        Path excluded = write("Excluded.xml", "malformed source", StandardCharsets.UTF_8);
        Path oversize = write("Oversize.xml", "x".repeat(2 * 1024 * 1024 + 1), StandardCharsets.UTF_8);
        Files.createDirectory(excluded.resolveSibling("Directory.xml"));
        ExtractionContext context = new ExtractionContext(null, null);
        context.setFileSelector(FileSelector.of(List.of(), List.of("**/Excluded.xml")));
        var inputs = MyBatisXmlInputs.read(project, context);
        assertThat(inputs.declarations()).isEmpty();
        assertThat(inputs.fragments()).isEmpty();
        assertThat(inputs.mappers()).isEmpty();
        assertThat(context.diagnostics()).singleElement().satisfies(d -> {
            assertThat(d.code()).isEqualTo("mybatis.xml_parse_failure");
            assertThat(d.sourceLocation()).endsWith(oversize.getFileName().toString());
            assertThat(d.details()).containsEntry("reason", "xml_input_limit");
            assertThat(d.evidence().getFirst().precision()).isEqualTo(EvidencePrecision.FILE_LEVEL);
        });
    }

    @Test
    void fileDisappearingAfterAdmissionRemainsAnIoFailure() throws IOException {
        Path file = write("Missing.xml", "<mapper namespace=\"x\"/>", StandardCharsets.UTF_8);
        ExtractionContext context = new ExtractionContext(null, null) {
            @Override public boolean accepts(Path root, Path candidate) {
                if (candidate.equals(file)) {
                    try {
                        Files.delete(candidate);
                    } catch (IOException ex) {
                        throw new AssertionError(ex);
                    }
                }
                return true;
            }
        };
        assertThatThrownBy(() -> MyBatisXmlInputs.read(project, context))
                .isInstanceOf(IllegalStateException.class).hasCauseInstanceOf(IOException.class);
        assertThat(context.diagnostics()).isEmpty();
    }

    @Test
    void discoversStatementsAndFragmentSelectorsWithoutFlatteningIncludes() throws IOException {
        write("Mapper.xml", """
                <mapper namespace="demo.Mapper">
                  <sql id="columns">from default_table</sql>
                  <sql id="columns" databaseId="vendor">from vendor_table</sql>
                  <select id="q">SELECT * <include refid="columns"/></select>
                  <insert id="write" databaseId="vendor" lang="custom.Driver">
                    <selectKey keyProperty="id">select * from ignored_secondary</selectKey>
                    INSERT INTO target VALUES (1)
                  </insert>
                </mapper>
                """, StandardCharsets.UTF_8);
        var inputs = MyBatisXmlInputs.read(project, new ExtractionContext(null, null));
        assertThat(inputs.declarations()).extracting(MyBatisAnalysis.Declaration::id)
                .containsExactly("mybatis.statement:demo.Mapper.q", "mybatis.statement:demo.Mapper.write");
        assertThat(inputs.fragments()).extracting(MyBatisAnalysis.Fragment::databaseId).containsExactly("", "vendor");
        var query = inputs.declarations().getFirst();
        assertThat(query.sql().children()).extracting(MyBatisAnalysis.Node::tag).containsExactly("#text", "include");
        assertThat(query.sourceSql()).doesNotContain("default_table", "vendor_table");
        var write = inputs.declarations().getLast();
        assertThat(write.sourceSql()).contains("INSERT INTO target").doesNotContain("ignored_secondary");
        assertThat(write.unresolvedReason()).isEqualTo("unsupported_language_driver");
        assertThat(Set.of(query.databaseId(), write.databaseId())).containsExactlyInAnyOrder("", "vendor");
    }

    @Test
    void preservesTypedAbortFromIntakeBoundary() throws IOException {
        Path file = write("Mapper.xml", "<mapper namespace=\"demo.Abort\"/>", StandardCharsets.UTF_8);
        String path = "src/main/resources/Mapper.xml";
        Diagnostic diagnostic = new Diagnostic("mybatis.sql_analysis_aborted", DiagnosticSeverity.ERROR,
                "Indexing cancelled", List.of(), path, List.of(), "Retry indexing", "test", "mybatis",
                Map.of("reason", "cancelled"));
        IndexingAbort abort = new IndexingAbort(diagnostic);
        ExtractionContext context = new ExtractionContext(null, null) {
            @Override public boolean accepts(Path root, Path candidate) {
                if (candidate.equals(file)) throw abort;
                return super.accepts(root, candidate);
            }
        };
        assertThatThrownBy(() -> MyBatisXmlInputs.read(project, context)).isSameAs(abort);
        assertThat(abort.diagnostic()).isSameAs(diagnostic);
        assertThat(context.diagnostics()).isEmpty();
    }

    @Test
    void emitsNoPartialFactsFromMapperWithMalformedTail() throws IOException {
        write("Broken.xml", """
                <mapper namespace="demo.Broken">
                  <sql id="lost">lost_table</sql>
                  <select id="lost">SELECT * FROM lost_table</select>
                  <resultMap id="bad">
                </mapper>
                """, StandardCharsets.UTF_8);
        write("Healthy.xml", """
                <mapper namespace="demo.Healthy">
                  <select id="retained">SELECT * FROM healthy_table</select>
                </mapper>
                """, StandardCharsets.UTF_8);
        ExtractionContext context = new ExtractionContext(null, null);
        var inputs = MyBatisXmlInputs.read(project, context);
        assertThat(inputs.declarations()).extracting(MyBatisAnalysis.Declaration::id)
                .containsExactly("mybatis.statement:demo.Healthy.retained");
        assertThat(inputs.mappers()).extracting(MyBatisAnalysis.Mapper::namespace).containsExactly("demo.Healthy");
        assertThat(inputs.fragments()).isEmpty();
        assertThat(context.diagnostics()).singleElement().satisfies(d -> {
            assertThat(d.details()).containsEntry("reason", "xml_parse_failure");
            assertThat(d.sourceLocation()).endsWith("Broken.xml");
            assertThat(d.evidence().getFirst().lineStart()).isEqualTo(5);
        });
    }

    @Test
    void boundsFormatSamplesAndCountsOmissions() throws IOException {
        for (int i = 0; i < 11; i++) {
            write("Broken%02d.xml".formatted(i), "<", StandardCharsets.UTF_8);
        }
        ExtractionContext context = new ExtractionContext(null, null);
        var inputs = MyBatisXmlInputs.read(project, context);
        context.flushDiagnosticBudgets();
        assertThat(inputs.declarations()).isEmpty();
        assertThat(context.diagnostics()).hasSize(8);
        assertThat(context.diagnostics().getFirst().sourceLocation()).endsWith("Broken00.xml");
        assertThat(context.diagnostics().getLast().sourceLocation()).endsWith("Broken07.xml");
        assertThat(context.diagnostics()).allSatisfy(d -> {
            assertThat(d.code()).isEqualTo("mybatis.xml_parse_failure");
            assertThat(d.details()).containsEntry("targetEmitted", false);
        });
        assertThat(context.diagnosticSummaries()).singleElement().satisfies(summary -> {
            assertThat(summary.code()).isEqualTo("mybatis.xml_parse_failure");
            assertThat(summary.omittedCount()).isEqualTo(3);
        });
    }

    @Test
    void rejectsAnEscapingMapperSymlinkBeforeReading(@TempDir Path outside) throws IOException {
        Path external = Files.writeString(outside.resolve("Outside.xml"),
                "<mapper namespace=\"demo.Outside\"><select id=\"q\">SELECT 1</select></mapper>");
        Path resources = Files.createDirectories(project.resolve("src/main/resources"));
        Files.createSymbolicLink(resources.resolve("Outside.xml"), external);
        write("Inside.xml", """
                <mapper namespace="demo.Inside"><select id="q">SELECT 2</select></mapper>
                """, StandardCharsets.UTF_8);
        ExtractionContext context = new ExtractionContext(null, null);
        var inputs = MyBatisXmlInputs.read(project, context);
        assertThat(inputs.declarations()).extracting(MyBatisAnalysis.Declaration::id)
                .containsExactly("mybatis.statement:demo.Inside.q");
        assertThat(inputs.mappers()).extracting(MyBatisAnalysis.Mapper::namespace).containsExactly("demo.Inside");
        assertThat(context.diagnostics()).singleElement().satisfies(d -> {
            assertThat(d.sourceLocation()).isEqualTo("retrieval-profile.yml");
            assertThat(d.code()).isEqualTo("plugin.unsafe_path");
            assertThat(d.details()).containsEntry("path", "src/main/resources/Outside.xml")
                    .containsEntry("reason", "matched_file_escapes_project_root");
        });
    }

    @Test
    void annotationScriptDoesNotAllowAPrologDoctypeOrSecondRoot() {
        var origin = new MyBatisAnalysis.Origin("demo/Mapper.java", 2, 4, EvidencePrecision.PARTIAL_LINE);
        assertThat(MyBatisXmlInputs.script("""
                <!DOCTYPE script [<!ENTITY table "outside">]>
                <script>SELECT * FROM &table;</script>
                """, origin)).isNull();
        assertThat(MyBatisXmlInputs.script("<script>SELECT 1</script><script>SELECT 2</script>", origin)).isNull();
        assertThat(MyBatisXmlInputs.script("<different>SELECT 1</different>", origin)).isNull();
        var valid = MyBatisXmlInputs.script("<script>SELECT 1</script>", origin);
        assertThat(valid).isNotNull();
        assertThat(valid.origin()).isEqualTo(origin);
        assertThat(valid.children()).singleElement().satisfies(node -> {
            assertThat(node.tag()).isEqualTo("#text");
            assertThat(node.text()).isEqualTo("SELECT 1");
            assertThat(node.origin()).isEqualTo(origin);
        });
    }

    private Path write(String name, String text, java.nio.charset.Charset encoding) throws IOException {
        Path resources = Files.createDirectories(project.resolve("src/main/resources"));
        return Files.writeString(resources.resolve(name), text, encoding);
    }
}
