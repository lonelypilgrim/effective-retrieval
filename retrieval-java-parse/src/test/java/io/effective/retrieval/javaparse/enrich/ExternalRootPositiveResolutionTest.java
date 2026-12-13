package io.effective.retrieval.javaparse.enrich;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import io.effective.retrieval.javaparse.JavaParseDiagnosticCodes;
import io.effective.retrieval.javaparse.JavaParseSettings;
import io.effective.retrieval.javaparse.spi.CallSiteQuery;
import io.effective.retrieval.javaparse.spi.CallTargetFacts;
import io.effective.retrieval.javaparse.spi.EnricherContext;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 260 (T044/SC-001/FR-007, T040b) — the POSITIVE recall golden through the ASM CALL-resolution
 * path. A caller's invoke into a class that lives ONLY in an out-of-tree jar resolves via
 * {@link AsmBytecodeEnricher#resolveCallSite} when (and only when) the jar's directory is declared as an
 * {@code externalDependencyRoots} entry. With the declaration removed, the jar is DENIED (never indexed)
 * and the call stays unresolved — proving opt-in (US1-AC2). The resolved target is surfaced at the
 * EXISTING {@code INFERRED} band with bytecode provenance (FR-007).
 */
class ExternalRootPositiveResolutionTest {

    private static final BytecodeFixtures.Source LIB = new BytecodeFixtures.Source(
            "com.lib.Greeter", "package com.lib; public class Greeter { public void greet() {} }");
    private static final BytecodeFixtures.Source CALLER = new BytecodeFixtures.Source(
            "com.app.Caller",
            "package com.app; import com.lib.Greeter; "
                    + "public class Caller { void run(Greeter g) { g.greet(); } }");

    private ProjectProfile profile(Path root) {
        return new ProjectProfile("test", root, List.of(), List.of(), Map.of(), List.of(), Map.of(), "gen");
    }

    /** Compile the lib into a temp classes dir, then pack it into an out-of-tree jar; return the jar path. */
    private Path buildExternalJar(Path baseDir, Path extDir) throws IOException {
        Path libClasses = BytecodeFixtures.compile(baseDir.resolve("libsrc"),
                baseDir.resolve("libsrc/classes"), List.of(LIB));
        Files.createDirectories(extDir);
        Path jar = extDir.resolve("greeter.jar");
        try (JarOutputStream jos = new JarOutputStream(Files.newOutputStream(jar));
                Stream<Path> walk = Files.walk(libClasses)) {
            for (Path p : walk.filter(x -> x.toString().endsWith(".class")).toList()) {
                String name = libClasses.relativize(p).toString().replace('\\', '/');
                jos.putNextEntry(new JarEntry(name));
                jos.write(Files.readAllBytes(p));
                jos.closeEntry();
            }
        }
        return jar;
    }

    private AsmBytecodeEnricher enricher(Path project, JavaParseSettings settings, List<Diagnostic> sink) {
        return AsmBytecodeEnricher.forRun(
                new EnricherContext(project, profile(project), ParseRunState.create(), sink::add), settings);
    }

    @Test
    void callResolvesViaExternalJarOnlyWhenItsDirectoryIsDeclared(@TempDir Path tmp) throws IOException {
        Path project = Files.createDirectories(tmp.resolve("project"));
        // The caller compiled in-tree (its own classes dir is a bytecodeRoot under the project).
        Path callerClasses = BytecodeFixtures.compileWithClasspath(project.resolve("appsrc"),
                project.resolve("target/classes"), List.of(CALLER),
                buildExternalJarClasspath(tmp));
        Path extDir = tmp.resolve("ext-cache");
        Path jar = buildExternalJar(tmp, extDir);

        // WITH the declaration: jar admitted, the external lib type enters the admitted-bytecode index
        // (resolveType) AND the caller's invoke resolves to com.lib.Greeter#greet at the INFERRED band.
        List<Diagnostic> sink = new ArrayList<>();
        JavaParseSettings withRoot = JavaParseSettings.from(new ProjectProfile("t", project, List.of(),
                List.of(), Map.of("java-parse", Map.of(
                        "bytecodeRoots", List.of(callerClasses.toString()),
                        "dependencyJars", List.of(jar.toString()),
                        "externalDependencyRoots", List.of(extDir.toString()))),
                List.of(), Map.of(), "gen"), d -> { });
        AsmBytecodeEnricher admitted = enricher(project, withRoot, sink);

        // SC-001 opt-in proof: the EXTERNAL lib type is in the admitted-bytecode index ONLY because the jar
        // was admitted under the declared root (this is the index effect external recall depends on).
        assertThat(admitted.resolveType(new io.effective.retrieval.javaparse.spi.TypeQuery("com.lib.Greeter")))
                .as("external lib type indexed because the jar's dir was declared").isPresent();
        Optional<CallTargetFacts> resolved =
                admitted.resolveCallSite(new CallSiteQuery("com.app.Caller", "run", 1, "greet", 0));
        assertThat(resolved).isPresent();
        assertThat(resolved.orElseThrow().declaringTypeFqn()).isEqualTo("com.lib.Greeter");
        assertThat(resolved.orElseThrow().descriptor()).isEqualTo("()V");
        assertThat(resolved.orElseThrow().confidence()).isEqualTo(Confidence.INFERRED);
        assertThat(resolved.orElseThrow().provenance().origin()).isEqualTo("bytecode");
        assertThat(sink).extracting(Diagnostic::code)
                .doesNotContain(JavaParseDiagnosticCodes.EXTERNAL_ROOT_DENIED);

        // WITHOUT the declaration (US1-AC2): the out-of-tree jar is DENIED and NEVER indexed, so the
        // external lib type is ABSENT from the admitted-bytecode index — external recall does not happen.
        List<Diagnostic> sink2 = new ArrayList<>();
        JavaParseSettings noRoot = JavaParseSettings.from(new ProjectProfile("t", project, List.of(),
                List.of(), Map.of("java-parse", Map.of(
                        "bytecodeRoots", List.of(callerClasses.toString()),
                        "dependencyJars", List.of(jar.toString()))),
                List.of(), Map.of(), "gen"), d -> { });
        AsmBytecodeEnricher deniedEnricher = enricher(project, noRoot, sink2);

        assertThat(deniedEnricher.resolveType(
                new io.effective.retrieval.javaparse.spi.TypeQuery("com.lib.Greeter")))
                .as("external lib type NOT indexed when no root is declared").isEmpty();
        assertThat(sink2).extracting(Diagnostic::code)
                .contains(JavaParseDiagnosticCodes.EXTERNAL_ROOT_DENIED);
    }

    // ---- T040b: RELATIVE entry escaping projectRoot but landing UNDER a declared root → ADMIT --
    @Test
    void relativeEntryEscapingProjectRootButUnderDeclaredRootIsAdmitted(@TempDir Path tmp) throws IOException {
        // OFBiz-style: a relative ../cache path that escapes projectRoot, covered by a declared root.
        Path project = Files.createDirectories(tmp.resolve("project"));
        Path extDir = Files.createDirectories(tmp.resolve("cache"));
        Path jar = buildExternalJar(tmp, extDir);
        List<Diagnostic> sink = new ArrayList<>();
        ExternalRootGuard guard = ExternalRootGuard.create(project, List.of(extDir.toString()), "gen", sink::add);

        // From project, "../cache/greeter.jar" resolves to tmp/cache/greeter.jar (escapes project, under root).
        boolean admitted = guard.admit(Path.of("../cache/greeter.jar"));

        assertThat(admitted).isTrue();
        assertThat(sink).extracting(Diagnostic::code)
                .doesNotContain(JavaParseDiagnosticCodes.EXTERNAL_ROOT_DENIED);
        assertThat(jar).exists();
    }

    /** Build a single-element classpath string of the external jar's exploded classes for caller compilation. */
    private List<String> buildExternalJarClasspath(Path tmp) throws IOException {
        // Reuse the lib classes the jar is packed from so the caller compiles against com.lib.Greeter.
        Path libClasses = BytecodeFixtures.compile(tmp.resolve("cp-libsrc"),
                tmp.resolve("cp-libsrc/classes"), List.of(LIB));
        return List.of(libClasses.toString());
    }
}
