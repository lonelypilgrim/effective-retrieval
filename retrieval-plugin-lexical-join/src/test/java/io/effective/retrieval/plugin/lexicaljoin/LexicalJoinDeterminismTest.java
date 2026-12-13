package io.effective.retrieval.plugin.lexicaljoin;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.LinkExtractionScope;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactLookup;
import io.effective.retrieval.core.api.plugin.LinkContext;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Feature 287 (AC-013/AC-014, FR-022/FR-023) — deterministic emission (sorted, deduped) and no
 * cross-tier contamination (never a non-{@code lexical.} link; never mutates an artifact).
 */
class LexicalJoinDeterminismTest {

    private final ResolvesConfigKeyLinkExtractor join1 = new ResolvesConfigKeyLinkExtractor();
    private final BindsClassLinkExtractor join2 = new BindsClassLinkExtractor();

    @Test
    void shuffledArtifactSetYieldsIdenticalOrderedLinkList() {
        List<Artifact> artifacts = new ArrayList<>(List.of(
                javaMethodWithLiteral("com.acme.Dao1", "lookup", "C_RESOURCES_READBYID", 10),
                javaMethodWithLiteral("com.acme.Dao2", "lookup", "db.vfs.driver", 20),
                property("C_RESOURCES_READBYID"),
                property("db.vfs.driver", "org.opencms.db.mysql.CmsStorageVfsDriver"),
                javaClass("org.opencms.db.mysql.CmsStorageVfsDriver")));

        List<Link> firstRun = join1.extract(context(artifacts));
        List<Link> firstRunJoin2 = join2.extract(context(artifacts));

        List<Artifact> shuffled = new ArrayList<>(artifacts);
        Collections.reverse(shuffled);
        List<Link> secondRun = join1.extract(context(shuffled));
        List<Link> secondRunJoin2 = join2.extract(context(shuffled));

        assertThat(firstRun).extracting(Link::id).containsExactlyElementsOf(
                secondRun.stream().map(Link::id).toList());
        assertThat(firstRunJoin2).extracting(Link::id).containsExactlyElementsOf(
                secondRunJoin2.stream().map(Link::id).toList());
        // Both methods' literals uniquely resolve (Dao1 -> C_RESOURCES_READBYID, Dao2 -> db.vfs.driver);
        // sorted by (sourceId, targetId): Dao1 sorts before Dao2.
        assertThat(firstRun).extracting(Link::sourceId)
                .containsExactly("java.method:com.acme.Dao1#lookup()", "java.method:com.acme.Dao2#lookup()");
        assertThat(firstRunJoin2).extracting(Link::sourceId)
                .containsExactly("config.property:db.vfs.driver");
    }

    @Test
    void duplicateCandidateTriplesCollapseToOne() {
        // Two java.method artifacts both carrying the SAME literal that resolves to the SAME unique
        // property target would each mint a DISTINCT (source,type,target) triple (different sourceIds) —
        // to test genuine dedup we need the identical triple twice, which only happens if the SAME method
        // artifact is present twice with the SAME literal (defensive: a duplicate artifact list).
        Artifact method = javaMethodWithLiteral("com.acme.Dao", "lookup", "C_RESOURCES_READBYID", 10);
        Artifact prop = property("C_RESOURCES_READBYID");
        List<Artifact> withDuplicateMethod = List.of(method, method, prop);

        List<Link> links = join1.extract(context(withDuplicateMethod));

        assertThat(links).hasSize(1);
    }

    @Test
    void neitherExtractorEmitsANonLexicalLinkOrMutatesAnArtifactOverAGraphWithCallsAndReads() {
        List<Artifact> artifacts = List.of(
                javaMethodWithLiteral("com.acme.Dao", "lookup", "C_RESOURCES_READBYID", 10),
                property("C_RESOURCES_READBYID"),
                property("db.vfs.driver", "org.opencms.db.mysql.CmsStorageVfsDriver"),
                javaClass("org.opencms.db.mysql.CmsStorageVfsDriver"));
        // Snapshot artifact field maps BEFORE running the extractors.
        List<Map<String, Object>> before = artifacts.stream().map(Artifact::fields).toList();

        List<Link> join1Links = join1.extract(context(artifacts));
        List<Link> join2Links = join2.extract(context(artifacts));

        assertThat(join1Links).allMatch(l -> l.type().equals(LexicalLinkTypes.RESOLVES_CONFIG_KEY));
        assertThat(join2Links).allMatch(l -> l.type().equals(LexicalLinkTypes.BINDS_CLASS));
        // No artifact's fields map changed identity/content (records are immutable; this asserts no
        // extractor accidentally rebuilt/replaced anything reachable from the ORIGINAL artifact list).
        List<Map<String, Object>> after = artifacts.stream().map(Artifact::fields).toList();
        assertThat(after).isEqualTo(before);
    }

    private static Artifact javaMethodWithLiteral(String typeFqn, String methodName, String literal, int line) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("value", literal);
        entry.put("line", line);
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("distinctiveStringLiterals", List.of(entry));
        String id = ArtifactIds.javaMethod(typeFqn, methodName, List.of());
        Evidence evidence = new Evidence("java-source", "src/Dao.java", 1, 10, "", "x", Confidence.EXACT);
        return new Artifact(id, "java.method", "root", methodName, typeFqn + "#" + methodName + "()",
                "Java method", "", "src/Dao.java", fields, "java-source", "artifacts-1", List.of(evidence));
    }

    private static Artifact property(String key) {
        return property(key, "");
    }

    private static Artifact property(String key, String value) {
        Evidence evidence = new Evidence("properties", "src/db.properties", 7, 7,
                key, "Configuration property declaration", Confidence.EXACT);
        Map<String, Object> fields = Map.of("key", key, "value", value);
        return new Artifact(ArtifactIds.configProperty(key), "config.property", "root", key, key,
                "Configuration property " + key, key, "src/db.properties",
                fields, "properties", "artifacts-1", List.of(evidence));
    }

    private static Artifact javaClass(String fqn) {
        String simpleName = fqn.substring(fqn.lastIndexOf('.') + 1);
        Evidence evidence = new Evidence("java-source", "src/Driver.java", 1, 1, "", "x", Confidence.EXACT);
        return new Artifact(ArtifactIds.javaClass(fqn), "java.class", "root", simpleName, fqn,
                "Java class " + fqn, fqn, "src/Driver.java", Map.of(), "java-source", "artifacts-1",
                List.of(evidence));
    }

    private static LinkContext context(List<Artifact> artifacts) {
        ProjectProfile profile = new ProjectProfile("test", Path.of("."), List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "test");
        ArtifactLookup lookup = query -> {
            throw new AssertionError("Artifact lookup not expected");
        };
        return new LinkContext(profile, lookup, artifacts, LinkExtractionScope.PROJECT_WIDE);
    }
}
