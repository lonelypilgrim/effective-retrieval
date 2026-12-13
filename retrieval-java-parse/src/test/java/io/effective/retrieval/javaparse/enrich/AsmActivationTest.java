package io.effective.retrieval.javaparse.enrich;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import io.effective.retrieval.javaparse.JavaParseDiagnosticCodes;
import io.effective.retrieval.javaparse.JavaParseSettings;
import io.effective.retrieval.javaparse.spi.EnricherContext;
import io.effective.retrieval.javaparse.spi.TypeQuery;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 241 (T043/FR-011): the java-parse.enrichers.asm activation knob drives the ASM enricher.
 * {@code off} fully suppresses bytecode reading even when compiled roots exist (emitting
 * {@code java.parse.asm.skipped reason=disabled-by-profile}); {@code on}/{@code auto} build the index;
 * explicit {@code bytecodeRoots} override auto-discovery.
 */
class AsmActivationTest {

    private static final BytecodeFixtures.Source BASE = new BytecodeFixtures.Source(
            "com.ex.Base", "package com.ex; public class Base {}");
    private static final BytecodeFixtures.Source CHILD = new BytecodeFixtures.Source(
            "com.ex.Child", "package com.ex; public class Child extends Base {}");

    private Path classes(Path dir) throws IOException {
        return BytecodeFixtures.compile(dir, dir.resolve("target/classes"), List.of(BASE, CHILD));
    }

    private EnricherContext context(Path projectRoot, Map<String, Object> pluginSettings, List<Diagnostic> sink) {
        ProjectProfile profile = new ProjectProfile("test", projectRoot, List.of(), List.of(),
                pluginSettings, List.of(), Map.of(), "gen-1");
        return new EnricherContext(projectRoot, profile, ParseRunState.create(), sink::add);
    }

    private JavaParseSettings settings(Map<String, Object> pluginSettings) {
        ProjectProfile profile = new ProjectProfile("test", Path.of("."), List.of(), List.of(),
                pluginSettings, List.of(), Map.of(), "gen-1");
        return JavaParseSettings.from(profile, d -> { });
    }

    @Test
    void asmOffSuppressesBytecodeEvenWhenRootsExist(@TempDir Path dir) throws IOException {
        classes(dir);
        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of("java-parse", Map.of("enrichers", Map.of("asm", "off")));
        EnricherContext context = context(dir, ps, sink);

        AsmBytecodeEnricher enricher = AsmBytecodeEnricher.forRun(context, settings(ps));

        assertThat(enricher.isAvailable(context)).isFalse();
        assertThat(enricher.resolveType(new TypeQuery("com.ex.Child"))).isEmpty();
        List<Diagnostic> skipped = BytecodeFixtures.withCode(sink, JavaParseDiagnosticCodes.ASM_SKIPPED);
        assertThat(skipped).anySatisfy(d ->
                assertThat(d.details()).containsEntry("reason", "disabled-by-profile"));
        // No index build ⇒ no asm.enabled.
        assertThat(BytecodeFixtures.withCode(sink, JavaParseDiagnosticCodes.ASM_ENABLED)).isEmpty();
    }

    @Test
    void asmOnBuildsIndexWhenRootsExist(@TempDir Path dir) throws IOException {
        classes(dir);
        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of("java-parse", Map.of("enrichers", Map.of("asm", "on")));
        EnricherContext context = context(dir, ps, sink);

        AsmBytecodeEnricher enricher = AsmBytecodeEnricher.forRun(context, settings(ps));

        assertThat(enricher.resolveType(new TypeQuery("com.ex.Child"))).isPresent();
        assertThat(BytecodeFixtures.withCode(sink, JavaParseDiagnosticCodes.ASM_ENABLED)).hasSize(1);
    }

    @Test
    void asmAutoBuildsIndexWhenRootsPresent(@TempDir Path dir) throws IOException {
        classes(dir);
        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of("java-parse", Map.of("enrichers", Map.of("asm", "auto")));
        EnricherContext context = context(dir, ps, sink);

        AsmBytecodeEnricher enricher = AsmBytecodeEnricher.forRun(context, settings(ps));

        assertThat(enricher.resolveType(new TypeQuery("com.ex.Child"))).isPresent();
    }

    @Test
    void explicitBytecodeRootsOverrideAutoDiscovery(@TempDir Path dir) throws IOException {
        // Compile into a NON-conventional dir that auto-discovery would not find by convention name.
        Path nonConventional = BytecodeFixtures.compile(dir, dir.resolve("out/bin"), List.of(BASE, CHILD));
        List<Diagnostic> sink = new ArrayList<>();
        Map<String, Object> ps = Map.of("java-parse",
                Map.of("bytecodeRoots", List.of(nonConventional.toString())));
        EnricherContext context = context(dir, ps, sink);

        AsmBytecodeEnricher enricher = AsmBytecodeEnricher.forRun(context, settings(ps));

        assertThat(enricher.resolveType(new TypeQuery("com.ex.Child"))).isPresent();
    }
}
