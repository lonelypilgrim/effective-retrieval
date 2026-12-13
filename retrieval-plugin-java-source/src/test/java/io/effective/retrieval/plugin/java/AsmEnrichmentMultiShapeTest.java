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
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 241 (FR-006b/FR-009/SC-002c): bytecode-fact CONSUMPTION shapes beyond
 * {@link AsmEnrichmentConsumptionTest} (one class, super + disagreement). Here: multiple classes in one
 * file each enriched INDEPENDENTLY from their own FQN facts; enriched interfaces/annotations merge into
 * searchableText (so the external tokens are queryable); the source-derived interfaces/annotations fields
 * are NOT overwritten; and a per-FQN partial-fact set (super only) adds only the present enriched field.
 */
class AsmEnrichmentMultiShapeTest {

    private ProjectProfile profile(Path project) {
        return new ProjectProfile("test", project, List.of(), List.of("target/**"),
                Map.of(), List.of(), Map.of("java", List.of("src/main/java")), "gen");
    }

    private void write(Path project, String relative, String source) throws IOException {
        Path file = project.resolve("src/main/java/com/ex").resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, source);
    }

    private Artifact classNamed(List<Artifact> artifacts, String fqn) {
        return artifacts.stream().filter(a -> "java.class".equals(a.kind()))
                .filter(a -> a.qualifiedName().equals(fqn)).findFirst().orElseThrow();
    }

    @Test
    void multipleClassesInOneFileAreEachEnrichedFromTheirOwnFacts(@TempDir Path project) throws IOException {
        // Two top-level types in one compilation unit; the enricher returns DIFFERENT facts per FQN.
        write(project, "Pair.java",
                "package com.ex;\n"
                        + "public class Alpha extends LocalA {}\n"
                        + "class Beta extends LocalB {}\n");
        FakeEnricher enricher = new FakeEnricher(Map.of(
                "com.ex.Alpha", new TypeFacts("com.ex.Alpha", Optional.of("com.ex.ResolvedA"),
                        List.of(), List.of(), EnricherProvenance.bytecode("/o/Alpha.class", false),
                        Confidence.INFERRED),
                "com.ex.Beta", new TypeFacts("com.ex.Beta", Optional.of("com.ex.ResolvedB"),
                        List.of("com.ex.Mix"), List.of(), EnricherProvenance.bytecode("/o/Beta.class", false),
                        Confidence.INFERRED)));

        List<Artifact> artifacts = new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile(project), p -> true, null, enricher).artifacts();

        Artifact alpha = classNamed(artifacts, "com.ex.Alpha");
        Artifact beta = classNamed(artifacts, "com.ex.Beta");
        // Each carries ONLY its own resolved supertype.
        assertThat(alpha.fields()).containsEntry(JavaArtifactFields.ENRICHED_SUPER_TYPE, "com.ex.ResolvedA");
        assertThat(beta.fields()).containsEntry(JavaArtifactFields.ENRICHED_SUPER_TYPE, "com.ex.ResolvedB");
        // Beta's enriched interface did not leak onto Alpha.
        assertThat(alpha.fields()).doesNotContainKey(JavaArtifactFields.ENRICHED_INTERFACES);
        assertThat(beta.fields()).containsEntry(JavaArtifactFields.ENRICHED_INTERFACES, List.of("com.ex.Mix"));
    }

    @Test
    void enrichedInterfacesAndAnnotationsBecomeQueryableInSearchableText(@TempDir Path project)
            throws IOException {
        write(project, "Svc.java", "package com.ex; public class Svc {}\n");
        FakeEnricher enricher = new FakeEnricher(Map.of("com.ex.Svc",
                new TypeFacts("com.ex.Svc", Optional.empty(),
                        List.of("com.ex.ExternalApi"), List.of("com.ex.Transactional"),
                        EnricherProvenance.bytecode("/o/Svc.class", false), Confidence.INFERRED)));

        Artifact svc = classNamed(new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile(project), p -> true, null, enricher).artifacts(),
                "com.ex.Svc");

        // The external interface + annotation tokens are present in searchableText (so a query for the
        // external supertype/annotation token retrieves this class).
        assertThat(SearchableText.indexed(svc)).contains("com.ex.ExternalApi").contains("com.ex.Transactional");
        // No enriched supertype field since the facts carried none.
        assertThat(svc.fields()).doesNotContainKey(JavaArtifactFields.ENRICHED_SUPER_TYPE);
        assertThat(svc.fields()).containsEntry(JavaArtifactFields.ENRICHED_INTERFACES,
                List.of("com.ex.ExternalApi"));
        assertThat(svc.fields()).containsEntry(JavaArtifactFields.ENRICHED_ANNOTATIONS,
                List.of("com.ex.Transactional"));
    }

    @Test
    void sourceInterfacesAreNotOverwrittenByEnrichedInterfaces(@TempDir Path project) throws IOException {
        // Source declares one interface; bytecode reports a DIFFERENT resolved interface set.
        write(project, "Impl.java",
                "package com.ex; public class Impl implements LocalIface {}\n");
        FakeEnricher enricher = new FakeEnricher(Map.of("com.ex.Impl",
                new TypeFacts("com.ex.Impl", Optional.empty(),
                        List.of("com.ex.ResolvedExternalIface"), List.of(),
                        EnricherProvenance.bytecode("/o/Impl.class", false), Confidence.INFERRED)));

        Artifact impl = classNamed(new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile(project), p -> true, null, enricher).artifacts(),
                "com.ex.Impl");

        // FR-009: source-declared interface name is authoritative and unchanged...
        assertThat(impl.fields().get(JavaArtifactFields.INTERFACES).toString()).contains("LocalIface");
        // ...the resolved external interface lives ONLY in the additive enriched field.
        assertThat(impl.fields()).containsEntry(JavaArtifactFields.ENRICHED_INTERFACES,
                List.of("com.ex.ResolvedExternalIface"));
    }

    @Test
    void partialFactsAddOnlyThePresentEnrichedField(@TempDir Path project) throws IOException {
        write(project, "OnlySuper.java", "package com.ex; public class OnlySuper extends Local {}\n");
        // Facts carry a supertype but NO interfaces/annotations.
        FakeEnricher enricher = new FakeEnricher(Map.of("com.ex.OnlySuper",
                new TypeFacts("com.ex.OnlySuper", Optional.of("com.ex.ResolvedSuper"),
                        List.of(), List.of(),
                        EnricherProvenance.bytecode("/o/OnlySuper.class", false), Confidence.INFERRED)));

        Artifact onlySuper = classNamed(new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile(project), p -> true, null, enricher).artifacts(),
                "com.ex.OnlySuper");

        assertThat(onlySuper.fields()).containsEntry(JavaArtifactFields.ENRICHED_SUPER_TYPE,
                "com.ex.ResolvedSuper");
        // Empty interface/annotation fact lists do not create empty enriched-list fields.
        assertThat(onlySuper.fields()).doesNotContainKey(JavaArtifactFields.ENRICHED_INTERFACES);
        assertThat(onlySuper.fields()).doesNotContainKey(JavaArtifactFields.ENRICHED_ANNOTATIONS);
    }

    @Test
    void enrichedProvenanceRecordsOriginPathStalenessAndConfidence(@TempDir Path project)
            throws IOException {
        write(project, "Prov.java", "package com.ex; public class Prov {}\n");
        // A STALE bytecode fact: the provenance map must record every audit field exactly.
        FakeEnricher enricher = new FakeEnricher(Map.of("com.ex.Prov",
                new TypeFacts("com.ex.Prov", Optional.of("com.ex.Base"), List.of(), List.of(),
                        EnricherProvenance.bytecode("/out/com/ex/Prov.class", true), Confidence.INFERRED)));

        Artifact prov = classNamed(new JavaSourceArtifactExtractor()
                .extractWithDiagnostics(project, profile(project), p -> true, null, enricher).artifacts(),
                "com.ex.Prov");

        @SuppressWarnings("unchecked")
        Map<String, Object> provenance =
                (Map<String, Object>) prov.fields().get(JavaArtifactFields.ENRICHED_PROVENANCE);
        assertThat(provenance).containsEntry("origin", "bytecode")
                .containsEntry("bytecodePath", "/out/com/ex/Prov.class")
                .containsEntry("sourceNewerThanBytecode", true)
                .containsEntry("confidence", "INFERRED");
    }

    /** SPI enricher returning canned TypeFacts; available when it has any facts. */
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
