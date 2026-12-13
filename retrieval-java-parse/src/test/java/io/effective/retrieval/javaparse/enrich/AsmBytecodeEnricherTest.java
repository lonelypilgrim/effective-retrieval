package io.effective.retrieval.javaparse.enrich;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.javaparse.JavaParseDiagnosticCodes;
import io.effective.retrieval.javaparse.spi.EnricherContext;
import io.effective.retrieval.javaparse.spi.TypeFacts;
import io.effective.retrieval.javaparse.spi.TypeQuery;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 241 T029 (FR-006/SC-002c): the ASM enricher surfaces external supertype/interface/annotation
 * facts from compiled bytecode at {@code INFERRED} confidence with bytecode provenance, and the
 * resolved fact set is identical regardless of how many times the enricher is built (deterministic).
 */
class AsmBytecodeEnricherTest {

    private static final BytecodeFixtures.Source BASE = new BytecodeFixtures.Source(
            "com.ex.Base", "package com.ex; public class Base {}");
    private static final BytecodeFixtures.Source IFACE = new BytecodeFixtures.Source(
            "com.ex.Marker", "package com.ex; public interface Marker {}");
    private static final BytecodeFixtures.Source ANNO = new BytecodeFixtures.Source(
            "com.ex.Tag",
            "package com.ex; import java.lang.annotation.*; "
                    + "@Retention(RetentionPolicy.RUNTIME) public @interface Tag {}");
    private static final BytecodeFixtures.Source CHILD = new BytecodeFixtures.Source(
            "com.ex.Child",
            "package com.ex; @Tag public class Child extends Base implements Marker {}");

    private Path classes(Path dir) throws IOException {
        return BytecodeFixtures.compile(dir, dir.resolve("target/classes"),
                List.of(BASE, IFACE, ANNO, CHILD));
    }

    @Test
    void surfacesSupertypeInterfaceAnnotationWithInferredConfidenceAndProvenance(@TempDir Path dir)
            throws IOException {
        classes(dir);
        List<Diagnostic> sink = new ArrayList<>();
        EnricherContext context = BytecodeFixtures.context(dir, sink);
        AsmBytecodeEnricher enricher = AsmBytecodeEnricher.forRun(context);

        assertThat(enricher.isAvailable(context)).isTrue();
        Optional<TypeFacts> child = enricher.resolveType(new TypeQuery("com.ex.Child"));
        assertThat(child).isPresent();
        TypeFacts facts = child.orElseThrow();
        assertThat(facts.superType()).contains("com.ex.Base");
        assertThat(facts.interfaces()).containsExactly("com.ex.Marker");
        assertThat(facts.annotations()).contains("com.ex.Tag");
        assertThat(facts.confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(facts.provenance().origin()).isEqualTo("bytecode");
        assertThat(facts.provenance().bytecodePath()).isPresent();
        assertThat(facts.provenance().bytecodePath().orElseThrow()).endsWith("Child.class");
        assertThat(facts.provenance().sourceNewerThanBytecode()).isFalse();
    }

    @Test
    void emitsAsmEnabledDiagnosticWithRootCount(@TempDir Path dir) throws IOException {
        classes(dir);
        List<Diagnostic> sink = new ArrayList<>();
        AsmBytecodeEnricher.forRun(BytecodeFixtures.context(dir, sink));

        List<Diagnostic> enabled = BytecodeFixtures.withCode(sink, JavaParseDiagnosticCodes.ASM_ENABLED);
        assertThat(enabled).hasSize(1);
        assertThat(enabled.get(0).details()).containsKey("rootCount");
    }

    @Test
    void zeroMatchYieldsEmpty(@TempDir Path dir) throws IOException {
        classes(dir);
        AsmBytecodeEnricher enricher = AsmBytecodeEnricher.forRun(
                BytecodeFixtures.context(dir, new ArrayList<>()));
        assertThat(enricher.resolveType(new TypeQuery("com.ex.Absent"))).isEmpty();
    }

    @Test
    void noRootsSkipsWithDiagnosticAndIsUnavailable(@TempDir Path dir) throws IOException {
        // Empty project (no compiled classes): the enricher reports skipped + no-roots and is unavailable.
        List<Diagnostic> sink = new ArrayList<>();
        EnricherContext context = BytecodeFixtures.context(dir, sink);
        AsmBytecodeEnricher enricher = AsmBytecodeEnricher.forRun(context);

        assertThat(enricher.isAvailable(context)).isFalse();
        List<Diagnostic> skipped = BytecodeFixtures.withCode(sink, JavaParseDiagnosticCodes.ASM_SKIPPED);
        assertThat(skipped).anySatisfy(d -> assertThat(d.details()).containsEntry("reason", "no-roots"));
    }

    @Test
    void identicalInputYieldsIdenticalFacts(@TempDir Path a, @TempDir Path b) throws IOException {
        classes(a);
        classes(b);
        TypeFacts first = AsmBytecodeEnricher.forRun(BytecodeFixtures.context(a, new ArrayList<>()))
                .resolveType(new TypeQuery("com.ex.Child")).orElseThrow();
        TypeFacts second = AsmBytecodeEnricher.forRun(BytecodeFixtures.context(b, new ArrayList<>()))
                .resolveType(new TypeQuery("com.ex.Child")).orElseThrow();
        assertThat(second.superType()).isEqualTo(first.superType());
        assertThat(second.interfaces()).isEqualTo(first.interfaces());
        assertThat(second.annotations()).isEqualTo(first.annotations());
    }

    @Test
    void factIndexIsBuiltOncePerRunState(@TempDir Path dir) throws IOException {
        classes(dir);
        List<Diagnostic> sink = new ArrayList<>();
        EnricherContext context = BytecodeFixtures.context(dir, sink);
        // Two enrichers sharing one run state simulate two extractors: the index (and its enabled
        // diagnostic) is built exactly once.
        AsmBytecodeEnricher.forRun(context);
        AsmBytecodeEnricher.forRun(context);
        assertThat(BytecodeFixtures.withCode(sink, JavaParseDiagnosticCodes.ASM_ENABLED)).hasSize(1);
    }
}
