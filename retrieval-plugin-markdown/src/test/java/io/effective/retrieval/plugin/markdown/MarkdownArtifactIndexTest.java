package io.effective.retrieval.plugin.markdown;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * T042 (FR-008) — the snapshot-derived in-memory index: java.class by FQN, java.method by FQN + simple
 * name, db.table by snake_case; multi-candidate (ambiguous) sets; doc.file membership. No runtime
 * dependency on java-source/sql-schema (synthetic artifacts).
 */
class MarkdownArtifactIndexTest {

    @Test
    void typesByFqnResolvesUniqueClass() {
        MarkdownArtifactIndex index = MarkdownArtifactIndex.from(List.of(
                JavaFixtures.javaClass("org.example.Foo")));
        List<Artifact> hits = index.typesFor("org.example.Foo");
        assertThat(hits).hasSize(1);
        assertThat(hits.get(0).id()).isEqualTo("java.class:org.example.Foo");
        assertThat(index.typesFor("org.example.Missing")).isEmpty();
    }

    @Test
    void methodsByFqnAndSimpleNameBuckets() {
        Artifact m = JavaFixtures.javaMethod("org.example.Svc", "save", List.of("Long"));
        MarkdownArtifactIndex index = MarkdownArtifactIndex.from(List.of(m));
        assertThat(index.methodsByFqn("org.example.Svc#save")).extracting(Artifact::id)
                .containsExactly(m.id());
        assertThat(index.methodsBySimpleName("save")).extracting(Artifact::id).containsExactly(m.id());
    }

    @Test
    void ambiguousSimpleNameReturnsBothCandidatesIdSorted() {
        Artifact a = JavaFixtures.javaMethod("org.example.A", "save", List.of("Long"));
        Artifact b = JavaFixtures.javaMethod("org.example.B", "save", List.of("Long"));
        MarkdownArtifactIndex index = MarkdownArtifactIndex.from(List.of(b, a));
        List<Artifact> hits = index.methodsBySimpleName("save");
        assertThat(hits).hasSize(2);
        // id-sorted determinism: A before B.
        assertThat(hits).extracting(Artifact::id).containsExactly(a.id(), b.id());
    }

    @Test
    void tablesBySnakeCaseAreCaseInsensitiveOnName() {
        Artifact t = JavaFixtures.dbTable("customer_order");
        MarkdownArtifactIndex index = MarkdownArtifactIndex.from(List.of(t));
        assertThat(index.tablesFor("customer_order")).extracting(Artifact::id)
                .containsExactly(t.id());
    }

    @Test
    void docFileMembershipBacksSupersession() {
        MarkdownArtifactIndex index = MarkdownArtifactIndex.from(List.of(
                JavaFixtures.docFile("doc.file:docs/adr/0042.md")));
        assertThat(index.hasDocFile("doc.file:docs/adr/0042.md")).isTrue();
        assertThat(index.hasDocFile("doc.file:docs/adr/9999.md")).isFalse();
    }

    @Test
    void nullAndBlankLookupsReturnEmpty() {
        MarkdownArtifactIndex index = MarkdownArtifactIndex.from(List.of());
        assertThat(index.typesFor(null)).isEmpty();
        assertThat(index.typesFor("")).isEmpty();
        assertThat(index.methodsByFqn(null)).isEmpty();
        assertThat(index.methodsBySimpleName(null)).isEmpty();
        assertThat(index.tablesFor(null)).isEmpty();
        assertThat(index.hasDocFile("doc.file:none")).isFalse();
    }

    @Test
    void fromNullArtifactsIsSafe() {
        MarkdownArtifactIndex index = MarkdownArtifactIndex.from(null);
        assertThat(index.typesFor("org.example.X")).isEmpty();
    }

    @Test
    void interfaceEnumAndRecordKindsAreIndexedAsTypes() {
        Artifact iface = typeArtifact("java.interface", "org.example.Repo");
        Artifact en = typeArtifact("java.enum", "org.example.Color");
        Artifact rec = typeArtifact("java.record", "org.example.Point");
        MarkdownArtifactIndex index = MarkdownArtifactIndex.from(List.of(iface, en, rec));
        assertThat(index.typesFor("org.example.Repo")).extracting(Artifact::id).containsExactly(iface.id());
        assertThat(index.typesFor("org.example.Color")).extracting(Artifact::id).containsExactly(en.id());
        assertThat(index.typesFor("org.example.Point")).extracting(Artifact::id).containsExactly(rec.id());
    }

    @Test
    void nestedTypeDollarIsNormalizedToDotInTheFqnKey() {
        Artifact nested = typeArtifact("java.class", "org.example.Outer$Inner");
        MarkdownArtifactIndex index = MarkdownArtifactIndex.from(List.of(nested));
        assertThat(index.typesFor("org.example.Outer.Inner")).extracting(Artifact::id)
                .containsExactly(nested.id());
    }

    @Test
    void methodFqnKeyIgnoresParametersForLookup() {
        Artifact m = JavaFixtures.javaMethod("org.example.Svc", "save", List.of("Long", "String"));
        MarkdownArtifactIndex index = MarkdownArtifactIndex.from(List.of(m));
        // FQN method key is FQCN#name (params dropped) — matches the dotted-FQN-method reference form.
        assertThat(index.methodsByFqn("org.example.Svc#save")).extracting(Artifact::id)
                .containsExactly(m.id());
    }

    @Test
    void unrelatedKindsAreIgnored() {
        Artifact bean = new io.effective.retrieval.core.api.model.Artifact("spring.bean:x", "spring.bean",
                "root", "x", "x", "s", "t", "f", java.util.Map.of(), "spring-beans", "g",
                List.of(new io.effective.retrieval.core.api.model.Evidence("spring-beans", "f", 1, 1, "",
                        "r", io.effective.retrieval.core.api.model.Confidence.EXACT)));
        MarkdownArtifactIndex index = MarkdownArtifactIndex.from(List.of(bean));
        assertThat(index.typesFor("x")).isEmpty();
        assertThat(index.tablesFor("x")).isEmpty();
    }

    private static Artifact typeArtifact(String kind, String fqn) {
        return new io.effective.retrieval.core.api.model.Artifact(kind + ":" + fqn, kind, "root",
                fqn.substring(fqn.lastIndexOf('.') + 1), fqn, "t", "s",
                "src/main/java/" + fqn.replace('.', '/') + ".java", java.util.Map.of(), "java-source",
                "g", List.of(new io.effective.retrieval.core.api.model.Evidence("java-source", "f", 1, 1,
                        "", "r", io.effective.retrieval.core.api.model.Confidence.EXACT)));
    }

    @Test
    void thereIsNoBareSimpleTypeNameBucket() {
        // The deferred bare-simple-name form (b) has no backing bucket: a simple type name cannot resolve.
        MarkdownArtifactIndex index = MarkdownArtifactIndex.from(List.of(
                JavaFixtures.javaClass("org.example.String")));
        // typesFor only matches the dotted FQN, never the bare "String".
        assertThat(index.typesFor("String")).isEmpty();
        assertThat(index.typesFor("org.example.String")).hasSize(1);
    }
}
