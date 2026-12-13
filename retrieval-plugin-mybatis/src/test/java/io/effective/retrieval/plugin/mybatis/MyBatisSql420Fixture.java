package io.effective.retrieval.plugin.mybatis;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactLookupResult;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.ResolutionState;
import io.effective.retrieval.core.api.plugin.ArtifactLookup;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.LinkContext;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

final class MyBatisSql420Fixture {
    private final Path project;
    private final MyBatisMapperFixture files;

    MyBatisSql420Fixture(Path project) {
        this.project = project;
        this.files = MyBatisMapperFixture.at(project);
    }

    void mapper(String file, String namespace, String body) throws IOException {
        files.mapper("mappers/" + file, namespace, body);
    }

    Index index() {
        ProjectProfile profile = new ProjectProfile("sql-lineage-420", project, List.of(), List.of(), Map.of(),
                List.of(), Map.of(), "test");
        ArtifactLookup lookup = query -> new ArtifactLookupResult(query, List.of(), ResolutionState.UNRESOLVED,
                List.of());
        ParseRunState state = ParseRunState.create();
        ExtractionContext extraction = new ExtractionContext(profile, lookup);
        extraction.setPluginId("mybatis");
        extraction.setParseRunState(state);
        MyBatisRetrievalPlugin plugin = new MyBatisRetrievalPlugin();
        List<Artifact> artifacts = plugin.artifactExtractors().getFirst().extract(project, extraction);
        LinkContext linking = new LinkContext(profile, lookup, artifacts, LinkExtractionScope.PROJECT_WIDE);
        linking.setPluginId("mybatis");
        linking.setParseRunState(state);
        List<Link> links = plugin.linkExtractors().getFirst().extract(linking);
        List<Diagnostic> diagnostics = new ArrayList<>(extraction.diagnostics());
        diagnostics.addAll(linking.diagnostics());
        return new Index(artifacts, links, diagnostics);
    }

    static String path(String file) {
        return "src/main/resources/mappers/" + file;
    }

    static String statementId(String namespace, String method) {
        return "mybatis.statement:" + namespace + "." + method;
    }

    static String table(String schema, String name) {
        return tableId("@missing", "u:" + schema, "u:" + name);
    }

    static String tableId(String catalog, String schema, String name) {
        return "db.table:catalog=" + catalog + ";schema=" + schema + ";table=" + name;
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> analysis(Artifact statement) {
        return (Map<String, Object>) statement.fields().get("mybatis.analysis");
    }

    @SuppressWarnings("unchecked")
    static Map<String, Object> dependency(Link link) {
        return (Map<String, Object>) link.fields().get("mybatis.analysis");
    }

    @SuppressWarnings("unchecked")
    static List<Map<String, Object>> support(Link link) {
        return (List<Map<String, Object>>) dependency(link).get("support");
    }

    static void assertComplete(Artifact statement) {
        assertThat(analysis(statement)).containsEntry("coverage", "COMPLETE")
                .containsEntry("reasonCodes", List.of());
    }

    static void assertSingleSupport(Link link, String path, int line, Confidence confidence) {
        String provenance = confidence == Confidence.INFERRED ? "JSQLPARSER" : "REGEX_FALLBACK";
        assertThat(link.producer()).isEqualTo("mybatis");
        assertThat(link.confidence()).isEqualTo(confidence);
        assertThat(link.id()).isEqualTo(link.sourceId() + ":" + link.type() + ":" + link.targetId());
        assertThat(link.evidence()).singleElement().satisfies(evidence -> {
            assertThat(evidence.producer()).isEqualTo("mybatis");
            assertThat(evidence.sourcePath()).isEqualTo(path);
            assertThat(evidence.lineStart()).isEqualTo(line);
            assertThat(evidence.lineEnd()).isEqualTo(line);
            assertThat(evidence.precision()).isEqualTo(EvidencePrecision.PARTIAL_LINE);
            assertThat(evidence.confidence()).isEqualTo(confidence);
        });
        assertThat(support(link)).singleElement().satisfies(support -> {
            assertThat(support).containsEntry("provenance", provenance)
                    .containsEntry("confidence", confidence.name())
                    .containsEntry("evidence", Map.of("path", path, "lineStart", line, "lineEnd", line,
                            "precision", "PARTIAL_LINE"));
        });
    }

    record Index(List<Artifact> artifacts, List<Link> links, List<Diagnostic> diagnostics) {
        Artifact artifact(String id) {
            List<Artifact> found = artifacts.stream().filter(artifact -> id.equals(artifact.id())).toList();
            assertThat(found).as("artifact %s", id).hasSize(1);
            return found.getFirst();
        }

        List<String> tableIds() {
            return artifacts.stream().filter(artifact -> "db.table".equals(artifact.kind()))
                    .map(Artifact::id).toList();
        }

        List<Link> from(String source) {
            return links.stream().filter(link -> source.equals(link.sourceId())).toList();
        }

        Link link(String source, String direction, String target) {
            List<Link> found = from(source).stream().filter(link -> direction.equals(link.type())
                    && target.equals(link.targetId())).toList();
            assertThat(found).as("%s %s %s", source, direction, target).hasSize(1);
            return found.getFirst();
        }

        List<Diagnostic> diagnosticsFor(String source) {
            return diagnostics.stream().filter(diagnostic -> diagnostic.affectedArtifactIds().contains(source))
                    .toList();
        }

        List<Evidence> tableEvidence(String id) {
            return artifact(id).evidence();
        }
    }
}
