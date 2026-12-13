package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.sdk.FileSelector;
import java.io.IOException;
import java.lang.classfile.Annotation;
import java.lang.classfile.AnnotationValue;
import java.lang.classfile.Attributes;
import java.lang.classfile.ClassFile;
import java.net.URISyntaxException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.ToolProvider;
import org.apache.ibatis.annotations.Select;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

final class MyBatisJava420Fixture {
    private static final String ANALYSIS = "mybatis.analysis";
    private final Path project;
    private final Path oracle;
    private final Map<String, Path> sources = new LinkedHashMap<>();

    MyBatisJava420Fixture(Path directory) throws IOException {
        project = Files.createDirectory(directory.resolve("project"));
        oracle = Files.createDirectory(directory.resolve("javac-output"));
    }

    void java(String sourceName, String source) throws IOException {
        Path file = project.resolve(source(sourceName));
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
        sources.put(sourceName, file);
    }

    static String source(String className) {
        return "src/main/java/" + className.replace('.', '/') + ".java";
    }

    static String statement(String owner, String method) {
        return "mybatis.statement:" + owner + "." + method;
    }

    static String table(String name) {
        return "db.table:catalog=@missing;schema=@missing;table=u:" + name;
    }

    Run index() {
        return index(Map.of());
    }

    Run index(Map<String, Object> myBatisSettings) {
        return index(myBatisSettings, List.of());
    }

    Run index(Map<String, Object> myBatisSettings, List<String> excludedSources) {
        assertThat(project.resolve("target")).doesNotExist();
        var profile = new ProjectProfile("java-420", project, List.of(), excludedSources,
                Map.of("mybatis", myBatisSettings), List.of(), Map.of("java.source", List.of("src/main/java")), "fixture");
        var plugin = new MyBatisRetrievalPlugin();
        var context = new ExtractionContext(profile, ignored -> null);
        context.setFileSelector(FileSelector.of(List.of(), excludedSources));
        List<Artifact> artifacts = plugin.artifactExtractors().getFirst().extract(project, context);
        var linking = new LinkContext(profile, ignored -> null, artifacts, LinkExtractionScope.PROJECT_WIDE);
        linking.setParseRunState(context.parseRunState());
        List<Link> links = plugin.linkExtractors().getFirst().extract(linking);
        List<Diagnostic> diagnostics = new ArrayList<>(context.diagnostics());
        diagnostics.addAll(linking.diagnostics());
        return new Run(artifacts, links, diagnostics);
    }

    Compilation compile() throws IOException, URISyntaxException {
        var compiler = ToolProvider.getSystemJavaCompiler();
        assertThat(compiler).as("The Java 25 test runtime must provide javac").isNotNull();
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        try (var files = compiler.getStandardFileManager(diagnostics, Locale.ROOT, StandardCharsets.UTF_8)) {
            String myBatisJar = Path.of(Select.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
            var inputs = files.getJavaFileObjectsFromPaths(sources.values());
            var options = List.of("--release", "25", "-proc:none", "-classpath", myBatisJar, "-d", oracle.toString());
            boolean success = compiler.getTask(null, files, diagnostics, options, null, inputs).call();
            var errors = diagnostics.getDiagnostics().stream()
                    .filter(diagnostic -> diagnostic.getKind() == javax.tools.Diagnostic.Kind.ERROR)
                    .map(diagnostic -> new CompileError(diagnostic.getCode(),
                            project.relativize(Path.of(diagnostic.getSource().toUri())).toString(),
                            diagnostic.getLineNumber()))
                    .toList();
            return new Compilation(success, errors, oracle);
        }
    }

    record CompileError(String code, String path, long line) {}

    record Compilation(boolean success, List<CompileError> errors, Path output) {
        void accepted() {
            assertThat(success).as("javac accepted the source fixture, diagnostics %s", errors).isTrue();
            assertThat(errors).isEmpty();
        }

        void rejected(CompileError... expected) {
            assertThat(success).isFalse();
            assertThat(errors).containsExactlyInAnyOrder(expected);
        }

        List<Annotation> annotations(String binaryName, String method) throws IOException {
            var type = ClassFile.of().parse(output.resolve(binaryName.replace('.', '/') + ".class"));
            var candidates = type.methods().stream().filter(m -> m.methodName().stringValue().equals(method)).toList();
            assertThat(candidates).as("javac emitted the requested method").hasSize(1);
            return candidates.getFirst().findAttribute(Attributes.runtimeVisibleAnnotations())
                    .orElseThrow().annotations();
        }
    }

    static List<String> strings(Annotation annotation, String member) {
        var values = (AnnotationValue.OfArray) value(annotation, member);
        return values.values().stream().map(AnnotationValue.OfString.class::cast)
                .map(AnnotationValue.OfString::stringValue).toList();
    }

    static AnnotationValue value(Annotation annotation, String member) {
        return annotation.elements().stream().filter(element -> element.name().stringValue().equals(member))
                .findFirst().orElseThrow().value();
    }

    static void assertJavacSql(Compilation compilation, String owner, String method, String verb, String... pieces)
            throws IOException {
        var annotations = compilation.annotations(owner, method);
        assertThat(annotations).singleElement().satisfies(annotation -> {
            assertThat(annotation.className().stringValue()).isEqualTo("Lorg/apache/ibatis/annotations/" + verb + ";");
            assertThat(strings(annotation, "value")).containsExactly(pieces);
        });
    }

    record Run(List<Artifact> artifacts, List<Link> links, List<Diagnostic> diagnostics) {
        void assertArtifacts(String... ids) {
            assertThat(artifacts).extracting(Artifact::id).containsExactlyInAnyOrder(ids);
            assertThat(artifacts).allSatisfy(artifact -> assertThat(artifact.producer()).isEqualTo("mybatis"));
        }

        Artifact artifact(String id) {
            var matches = artifacts.stream().filter(artifact -> artifact.id().equals(id)).toList();
            assertThat(matches).as("artifact %s", id).hasSize(1);
            return matches.getFirst();
        }

        List<Link> linksFrom(String id) {
            return links.stream().filter(link -> link.sourceId().equals(id)).toList();
        }

        void assertDiagnostics(String code, String id, String path, String reason) {
            assertThat(diagnostics).extracting(Diagnostic::code, Diagnostic::affectedArtifactIds,
                    Diagnostic::sourceLocation, diagnostic -> diagnostic.details().get("reason"))
                    .containsExactly(tuple(code, List.of(id), path, reason));
        }
    }

    record Origin(String path, int start, int end, EvidencePrecision precision) {
        static Origin line(String className, int line) {
            return new Origin(source(className), line, line, EvidencePrecision.EXACT_LINE);
        }

        static Origin range(String className, int start, int end) {
            return new Origin(source(className), start, end, EvidencePrecision.EXACT_RANGE);
        }

        Map<String, Object> fields() {
            return Map.of("path", path, "lineStart", start, "lineEnd", end, "precision", precision.name());
        }

        void assertEvidence(List<Evidence> evidence, Confidence confidence) {
            assertThat(evidence).extracting(Evidence::sourcePath, Evidence::lineStart, Evidence::lineEnd,
                    Evidence::precision, Evidence::producer, Evidence::confidence)
                    .containsExactly(tuple(path, start, end, precision, "mybatis", confidence));
        }
    }

    static Map<?, ?> detail(Artifact artifact) {
        Object fields = artifact.fields().get(ANALYSIS);
        assertThat(fields).isInstanceOf(Map.class);
        return (Map<?, ?>) fields;
    }

    static void assertStatement(Artifact statement, String sql, String kind, Origin declaration, String... tables) {
        assertThat(statement.kind()).isEqualTo("mybatis.statement");
        assertThat(statement.sourceLocation()).isEqualTo(declaration.path);
        assertThat(statement.fields()).containsEntry("sql", sql).containsEntry("statementKind", kind)
                .containsEntry("tables", List.of(tables));
        declaration.assertEvidence(statement.evidence(), Confidence.EXACT);
    }

    static void assertCoverage(Artifact statement, String coverage, String... reasons) {
        Map<?, ?> detail = detail(statement);
        assertThat(detail.get("coverage")).isEqualTo(coverage);
        assertThat(detail.get("reasonCodes")).isEqualTo(List.of(reasons));
    }

    static void assertOrigin(Artifact statement, String kind, Origin declaration) {
        Map<String, Object> fields = new LinkedHashMap<>(declaration.fields());
        fields.put("kind", kind);
        assertThat(detail(statement).get("origins")).isEqualTo(List.of(fields));
    }

    static Link link(Run run, String statement, String direction, String target) {
        var matches = run.linksFrom(statement).stream()
                .filter(link -> link.type().equals(direction) && link.targetId().equals(target)).toList();
        assertThat(matches).as("%s %s %s", statement, direction, target).hasSize(1);
        Link link = matches.getFirst();
        assertThat(link.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(link.producer()).isEqualTo("mybatis");
        return link;
    }

    static void assertDependency(Link link, Origin evidence, List<String> inputs, String applicability,
            int variant, List<Map<String, Object>> conditions) {
        Object fields = link.fields().get(ANALYSIS);
        var expected = new LinkedHashMap<String, Object>();
        expected.put("targetId", link.targetId());
        expected.put("direction", link.type());
        expected.put("applicability", applicability);
        expected.put("confidence", "INFERRED");
        expected.put("support", List.of(Map.of("provenance", "JSQLPARSER", "confidence", "INFERRED",
                "variant", variant, "conditions", conditions, "evidence", evidence.fields())));
        expected.put("omittedSupportCount", 0);
        if (!inputs.isEmpty()) {
            expected.put("sourceInputs", inputs);
        }
        assertThat(fields).isEqualTo(expected);
        evidence.assertEvidence(link.evidence(), Confidence.INFERRED);
    }

    static void assertCommon(Link link, Origin evidence, String... inputs) {
        assertDependency(link, evidence, List.of(inputs), "COMMON", 0, List.of());
    }
}
