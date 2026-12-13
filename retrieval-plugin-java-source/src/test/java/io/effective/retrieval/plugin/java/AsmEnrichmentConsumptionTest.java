package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.SearchableText;
import io.effective.retrieval.javaparse.spi.CallQuery;
import io.effective.retrieval.javaparse.spi.EnricherContext;
import io.effective.retrieval.javaparse.spi.EnricherId;
import io.effective.retrieval.javaparse.spi.EnricherProvenance;
import io.effective.retrieval.javaparse.spi.JavaSemanticEnricher;
import io.effective.retrieval.javaparse.spi.MethodFacts;
import io.effective.retrieval.javaparse.spi.TypeFacts;
import io.effective.retrieval.javaparse.spi.TypeQuery;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.api.Test;

/**
 * Feature 241 T037 (FR-006b/SC-002c) + T033b (FR-009): consuming ASM TypeFacts in the class-artifact
 * factory adds ADDITIVE enriched* fields (searchable) + provenance, keeps the artifact id-set identical
 * to the no-ASM run (topology-invariant), and NEVER overwrites a source-derived field — source wins on
 * disagreement.
 */
class AsmEnrichmentConsumptionTest {

    private ProjectProfile profile(Path project) {
        return new ProjectProfile("test", project, List.of(), List.of("target/**"),
                Map.of(), List.of(), Map.of("java", List.of("src/main/java")), "gen");
    }

    private void writeChild(Path project) throws IOException {
        Path file = project.resolve("src/main/java/com/ex/Child.java");
        Files.createDirectories(file.getParent());
        Files.writeString(file, "package com.ex;\npublic class Child extends LocalBase { }\n");
    }

    private Artifact classArtifact(List<Artifact> artifacts) {
        return artifacts.stream().filter(a -> "java.class".equals(a.kind()))
                .filter(a -> a.qualifiedName().equals("com.ex.Child"))
                .findFirst().orElseThrow();
    }

    @Test
    void enrichmentAddsAdditiveFieldsAndSearchableTextWithoutOverwritingSource(@TempDir Path project)
            throws IOException {
        writeChild(project);
        // Bytecode reports the ERASED/resolved external supertype FQN + an interface + an annotation.
        FakeEnricher enricher = new FakeEnricher(Map.of("com.ex.Child",
                new TypeFacts("com.ex.Child", Optional.of("com.ex.ResolvedBase"),
                        List.of("com.ex.Audited"), List.of("com.ex.Tag"),
                        EnricherProvenance.bytecode("/out/com/ex/Child.class", false), Confidence.INFERRED)));

        Artifact child = classArtifact(new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile(project), p -> true, null, enricher).artifacts());

        // Additive enriched* fields present.
        assertThat(child.fields()).containsEntry(JavaArtifactFields.ENRICHED_SUPER_TYPE, "com.ex.ResolvedBase");
        assertThat(child.fields()).containsEntry(JavaArtifactFields.ENRICHED_INTERFACES, List.of("com.ex.Audited"));
        assertThat(child.fields()).containsEntry(JavaArtifactFields.ENRICHED_ANNOTATIONS, List.of("com.ex.Tag"));
        assertThat(child.fields()).containsKey(JavaArtifactFields.ENRICHED_PROVENANCE);
        // Queryable: the bytecode supertype text is in searchableText.
        assertThat(SearchableText.indexed(child)).contains("com.ex.ResolvedBase").contains("com.ex.Audited");
        // Source-derived superclass is the source-written name (LocalBase), unchanged.
        assertThat(child.fields()).containsEntry(JavaArtifactFields.SUPERCLASS, "LocalBase");
    }

    @Test
    void sourceWinsOnDisagreementSourceFieldUnchangedOnlyEnrichedAdded(@TempDir Path project)
            throws IOException {
        writeChild(project);
        // Bytecode disagrees: it reports a DIFFERENT supertype than the source declares (LocalBase).
        FakeEnricher enricher = new FakeEnricher(Map.of("com.ex.Child",
                new TypeFacts("com.ex.Child", Optional.of("com.ex.CompletelyDifferentBase"),
                        List.of(), List.of(),
                        EnricherProvenance.bytecode("/out/com/ex/Child.class", false), Confidence.INFERRED)));

        List<Artifact> enriched = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile(project), p -> true, null, enricher).artifacts();
        Artifact child = classArtifact(enriched);

        // FR-009: the authoritative source-derived superclass is UNCHANGED.
        assertThat(child.fields()).containsEntry(JavaArtifactFields.SUPERCLASS, "LocalBase");
        // The bytecode disagreement is recorded ONLY in the additive enriched field.
        assertThat(child.fields()).containsEntry(JavaArtifactFields.ENRICHED_SUPER_TYPE,
                "com.ex.CompletelyDifferentBase");
    }

    @Test
    void topologyIdSetIsIdenticalWithAndWithoutEnrichment(@TempDir Path project) throws IOException {
        writeChild(project);
        FakeEnricher enricher = new FakeEnricher(Map.of("com.ex.Child",
                new TypeFacts("com.ex.Child", Optional.of("com.ex.ResolvedBase"),
                        List.of("com.ex.Audited"), List.of("com.ex.Tag"),
                        EnricherProvenance.bytecode("/out/com/ex/Child.class", false), Confidence.INFERRED)));

        List<String> withoutAsm = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile(project), p -> true, null, null).artifacts()
                .stream().map(Artifact::id).sorted().toList();
        List<String> withAsm = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile(project), p -> true, null, enricher).artifacts()
                .stream().map(Artifact::id).sorted().toList();

        // SC-002c: identical artifact id-set; enrichment is annotate-only.
        assertThat(withAsm).isEqualTo(withoutAsm);
    }

    @Test
    void noFactsForFqnLeavesArtifactExactlyAsUnenriched(@TempDir Path project) throws IOException {
        writeChild(project);
        FakeEnricher emptyEnricher = new FakeEnricher(Map.of());

        Artifact unenriched = classArtifact(new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile(project), p -> true, null, null).artifacts());
        Artifact enriched = classArtifact(new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile(project), p -> true, null, emptyEnricher).artifacts());

        assertThat(enriched.fields()).doesNotContainKey(JavaArtifactFields.ENRICHED_SUPER_TYPE);
        assertThat(enriched.searchableText()).isEqualTo(unenriched.searchableText());
        assertThat(enriched.fields()).isEqualTo(unenriched.fields());
    }

    /** A controlled SPI enricher returning canned TypeFacts keyed by FQN. */
    private static final class FakeEnricher implements JavaSemanticEnricher {
        private final Map<String, TypeFacts> facts;

        FakeEnricher(Map<String, TypeFacts> facts) {
            this.facts = facts;
        }

        @Override
        public EnricherId id() {
            return EnricherId.ASM_BYTECODE;
        }

        @Override
        public boolean isAvailable(EnricherContext context) {
            return !facts.isEmpty();
        }

        @Override
        public Optional<TypeFacts> resolveType(TypeQuery query) {
            return Optional.ofNullable(facts.get(query.fqn()));
        }

        @Override
        public Optional<MethodFacts> resolveCall(CallQuery query) {
            return Optional.empty();
        }
    }
}
