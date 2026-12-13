package io.effective.retrieval.plugin.sql;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 509 (SC-002, US3, TQ-004): a CREATE-only project's sql-schema output is byte-identical to the
 * merge base {@code a9605fb99}. The expected files under {@code 509/identity/} were written by THIS class
 * run in capture mode against the merge base's production code, never by hand:
 *
 * <pre>
 *   # in a merge-base tree, with this file and the 509/createonly fixture copied in:
 *   ./mvnw -o -q -pl retrieval-plugin-sql-schema -am test -Dtest=SqlScriptMergeBaseIdentityTest \
 *       -Dsql509.capture=&lt;dir&gt; -Dsurefire.failIfNoSpecifiedTests=false
 * </pre>
 *
 * The serialisation is canonical (maps sorted, every record component printed), so equal text means equal
 * output.
 */
class SqlScriptMergeBaseIdentityTest {

    @TempDir
    Path work;

    @ParameterizedTest
    @ValueSource(strings = {"createonly", "sample-enterprise-app", "enterprise-hardening-app"})
    void createOnlyOutputEqualsTheMergeBase(String project) throws IOException {
        String actual = render(projectRoot(project));

        String capture = System.getProperty("sql509.capture");
        if (capture != null) {
            Files.createDirectories(Path.of(capture));
            Files.writeString(Path.of(capture, project + ".txt"), actual, StandardCharsets.UTF_8);
            return;
        }
        String expected = new String(SqlScriptMergeBaseIdentityTest.class
                .getResourceAsStream("/509/identity/" + project + ".txt").readAllBytes(), StandardCharsets.UTF_8);
        assertThat(actual).isEqualTo(expected);
    }

    private Path projectRoot(String project) {
        if (project.equals("createonly")) {
            Path target = work.resolve("createonly");
            try {
                Path source = Path.of(SqlScriptMergeBaseIdentityTest.class.getResource("/509/createonly").toURI());
                Files.createDirectories(target.resolve("db"));
                Files.copy(source.resolve("db/schema.sql"), target.resolve("db/schema.sql"));
            } catch (IOException | java.net.URISyntaxException ex) {
                throw new IllegalStateException(ex);
            }
            return target;
        }
        Path sample = Path.of("samples", project);
        return Files.exists(sample) ? sample : Path.of("..").resolve(sample).normalize();
    }

    private static String render(Path root) {
        SqlSchemaExtractionResult result = new SqlSchemaExtractor().extractWithDiagnostics(root, SqlSchemaConfig.DEFAULT);
        ProjectProfile profile = new ProjectProfile("test", root, List.of(), List.of(), Map.of(), List.of(),
                Map.of(), "test");
        LinkContext context = new LinkContext(profile, query -> null, result.artifacts(),
                LinkExtractionScope.PROJECT_WIDE);
        List<Link> links = new ArrayList<>();
        new SqlSchemaRetrievalPlugin().linkExtractors().forEach(e -> links.addAll(e.extract(context)));
        StringBuilder out = new StringBuilder();
        for (Artifact a : result.artifacts()) {
            out.append("A ").append(canonical(List.of(a.id(), a.kind(), a.module(), a.name(), a.qualifiedName(),
                    a.summary(), a.searchableText(), a.sourceLocation(), a.fields(), a.producer(), a.generationId(),
                    a.evidence().stream().map(Object::toString).toList()))).append('\n');
        }
        for (Link l : links) {
            out.append("L ").append(canonical(List.of(l.id(), l.sourceId(), l.targetId(), l.type(),
                    l.confidence().name(), l.reason(), l.fields(), l.producer(), l.generationId(),
                    l.evidence().stream().map(Object::toString).toList()))).append('\n');
        }
        for (Diagnostic d : result.diagnostics()) {
            out.append("D ").append(canonical(List.of(d.code(), d.severity().name(), d.message(),
                    d.affectedArtifactIds(), String.valueOf(d.sourceLocation()),
                    d.evidence().stream().map(Object::toString).toList(), String.valueOf(d.recommendedAction()),
                    String.valueOf(d.generationId()), String.valueOf(d.producer()), d.details()))).append('\n');
        }
        out.append("ownerCapHits ").append(result.ownerPatternCapHits()).append('\n');
        return out.toString();
    }

    private static String canonical(Object value) {
        if (value instanceof Map<?, ?> map) {
            TreeMap<String, String> sorted = new TreeMap<>();
            map.forEach((k, v) -> sorted.put(String.valueOf(k), canonical(v)));
            return sorted.toString();
        }
        if (value instanceof List<?> list) {
            return list.stream().map(SqlScriptMergeBaseIdentityTest::canonical).toList().toString();
        }
        return String.valueOf(value);
    }
}
