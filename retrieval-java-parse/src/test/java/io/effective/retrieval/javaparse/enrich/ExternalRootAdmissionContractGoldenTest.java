package io.effective.retrieval.javaparse.enrich;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.javaparse.JavaParseDiagnosticCodes;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 260 (T060) — the executable CONTRACT GOLDEN mirroring EVERY row of
 * {@code contracts/external-root-admission.md} (candidate-admission table). One assertion per row:
 * the exact ADMIT/DENY decision and, for each DENY, the exact {@code external_root_denied} code.
 * Glob-base and {@code bytecodeRoots}-dir rows additionally assert the non-enumeration invariant via a
 * counting glob spy (expandGlob never runs for an out-of-gate base — I2).
 */
class ExternalRootAdmissionContractGoldenTest {

    private static final String GEN = "gen-1";

    private record Fixture(Path project, Path root, List<Diagnostic> sink, ExternalRootGuard guard) { }

    private Fixture fixture(Path tmp) throws IOException {
        Path project = Files.createDirectories(tmp.resolve("project"));
        Path root = Files.createDirectories(tmp.resolve("extroot"));
        List<Diagnostic> sink = new ArrayList<>();
        return new Fixture(project, root, sink, ExternalRootGuard.create(project, List.of(root.toString()), GEN, sink::add));
    }

    private boolean denied(List<Diagnostic> sink) {
        return sink.stream().anyMatch(d -> JavaParseDiagnosticCodes.EXTERNAL_ROOT_DENIED.equals(d.code()));
    }

    // Row: relative, real path under projectRoot (exists) → ADMIT (fast path)
    @Test
    void rowRelativeInTreeExistingAdmits(@TempDir Path tmp) throws IOException {
        Fixture f = fixture(tmp);
        Files.createFile(Files.createDirectories(f.project.resolve("lib")).resolve("dep.jar"));
        assertThat(f.guard.admit(Path.of("lib/dep.jar"))).isTrue();
        assertThat(denied(f.sink)).isFalse();
    }

    // Row: relative, in-tree path that does NOT exist → ADMIT (fast path → downstream no-op)
    @Test
    void rowRelativeInTreeMissingAdmits(@TempDir Path tmp) throws IOException {
        Fixture f = fixture(tmp);
        assertThat(f.guard.admit(Path.of("lib/absent.jar"))).isTrue();
        assertThat(denied(f.sink)).isFalse();
    }

    // Row: relative ../.. escaping projectRoot, no covering root → DENY
    @Test
    void rowRelativeEscapeNoRootDenies(@TempDir Path tmp) throws IOException {
        Fixture f = fixture(tmp);
        Files.createFile(Files.createDirectories(tmp.resolve("etc")).resolve("x.jar"));
        assertThat(f.guard.admit(Path.of("../etc/x.jar"))).isFalse();
        assertThat(denied(f.sink)).isTrue();
    }

    // Row: relative <root>/a/../b/x.jar re-entrant under root → ADMIT
    @Test
    void rowDotDotReentrantUnderRootAdmits(@TempDir Path tmp) throws IOException {
        Fixture f = fixture(tmp);
        Path b = Files.createDirectories(f.root.resolve("b"));
        Files.createDirectories(f.root.resolve("a"));
        Files.createFile(b.resolve("x.jar"));
        assertThat(f.guard.admit(f.root.resolve("a").resolve("..").resolve("b").resolve("x.jar"))).isTrue();
        assertThat(denied(f.sink)).isFalse();
    }

    // Row: absolute under a declared root → ADMIT
    @Test
    void rowAbsoluteUnderRootAdmits(@TempDir Path tmp) throws IOException {
        Fixture f = fixture(tmp);
        Path jar = Files.createFile(f.root.resolve("dep.jar"));
        assertThat(f.guard.admit(jar)).isTrue();
        assertThat(denied(f.sink)).isFalse();
    }

    // Row: absolute NOT under any declared root → DENY
    @Test
    void rowAbsoluteNotUnderRootDenies(@TempDir Path tmp) throws IOException {
        Fixture f = fixture(tmp);
        Path jar = Files.createFile(Files.createDirectories(tmp.resolve("else")).resolve("dep.jar"));
        assertThat(f.guard.admit(jar)).isFalse();
        assertThat(denied(f.sink)).isTrue();
    }

    // Row: absolute non-existent → DENY (can't prove)
    @Test
    void rowAbsoluteNonExistentDenies(@TempDir Path tmp) throws IOException {
        Fixture f = fixture(tmp);
        assertThat(f.guard.admit(f.root.resolve("absent.jar"))).isFalse();
        assertThat(denied(f.sink)).isTrue();
    }

    // Row: symlink inside declared root → target outside → DENY (real path)
    @Test
    @DisabledOnOs(OS.WINDOWS)
    void rowSymlinkInsideRootToOutsideDenies(@TempDir Path tmp) throws IOException {
        Fixture f = fixture(tmp);
        Path target = Files.createFile(Files.createDirectories(tmp.resolve("outside")).resolve("dep.jar"));
        Path link = f.root.resolve("link.jar");
        Files.createSymbolicLink(link, target);
        assertThat(f.guard.admit(link)).isFalse();
        assertThat(denied(f.sink)).isTrue();
    }

    // Row: in-tree symlink → target outside projectRoot → ADMIT (A9 preserved baseline)
    @Test
    @DisabledOnOs(OS.WINDOWS)
    void rowInTreeSymlinkToOutsideAdmits(@TempDir Path tmp) throws IOException {
        Fixture f = fixture(tmp);
        Path target = Files.createFile(Files.createDirectories(tmp.resolve("outside")).resolve("dep.jar"));
        Path inTreeLink = Files.createDirectories(f.project.resolve("lib")).resolve("link.jar");
        Files.createSymbolicLink(inTreeLink, target);
        // A9: in-tree relative entry takes the lexical fast path (no realpath), so it is admitted unchanged.
        assertThat(f.guard.admit(Path.of("lib/link.jar"))).isTrue();
        assertThat(denied(f.sink)).isFalse();
    }

    // Row: glob base under gate (declared root) → expand→admit each
    @Test
    void rowGlobBaseUnderRootExpands(@TempDir Path tmp) throws IOException {
        Fixture f = fixture(tmp);
        Path a = Files.createFile(f.root.resolve("a.jar"));
        AtomicInteger spy = new AtomicInteger();
        List<Path> resolved = AsmBytecodeEnricher.resolvePaths(f.project, List.of(f.root + "/*.jar"),
                f.guard, (g, p) -> {
                    spy.incrementAndGet();
                    return AsmBytecodeEnricher.realExpandForTest(g, p);
                });
        // Base under the declared root → expandGlob runs once and the concrete jar resolves.
        assertThat(spy.get()).isEqualTo(1);
        assertThat(resolved).containsExactly(a);
        assertThat(denied(f.sink)).isFalse();
    }

    // Row: glob base OUT of gate → DENY, NO enumeration (expandGlob spy never runs)
    @Test
    void rowGlobBaseOutOfGateDeniesWithoutEnumeration(@TempDir Path tmp) throws IOException {
        Fixture f = fixture(tmp);
        Path outside = Files.createDirectories(tmp.resolve("outside"));
        AtomicInteger spy = new AtomicInteger();
        List<Path> resolved = AsmBytecodeEnricher.resolvePaths(f.project, List.of(outside + "/*.jar"),
                f.guard, (g, p) -> { spy.incrementAndGet(); return List.of(); });
        assertThat(resolved).isEmpty();
        assertThat(spy.get()).as("no enumeration of out-of-gate base").isZero();
        assertThat(denied(f.sink)).isTrue();
    }

    // Row: bytecodeRoots DIRECTORY under gate (ASM) → ADMIT
    @Test
    void rowBytecodeDirUnderRootAdmits(@TempDir Path tmp) throws IOException {
        Fixture f = fixture(tmp);
        Path classes = Files.createDirectories(f.root.resolve("classes"));
        assertThat(f.guard.admit(classes)).isTrue();
        assertThat(denied(f.sink)).isFalse();
    }

    // Row: bytecodeRoots DIRECTORY out of gate (ASM) → DENY, no directory scan
    @Test
    void rowBytecodeDirOutOfGateDenies(@TempDir Path tmp) throws IOException {
        Fixture f = fixture(tmp);
        Path classes = Files.createDirectories(tmp.resolve("outside").resolve("classes"));
        AtomicInteger spy = new AtomicInteger();
        List<Path> resolved = AsmBytecodeEnricher.resolvePaths(f.project, List.of(classes.toString()),
                f.guard, (g, p) -> { spy.incrementAndGet(); return List.of(); });
        assertThat(resolved).isEmpty();
        assertThat(spy.get()).isZero();
        assertThat(denied(f.sink)).isTrue();
    }

    // Row: projectRoot == null, absolute under declared root → ADMIT
    @Test
    void rowNullProjectAbsoluteUnderRootAdmits(@TempDir Path tmp) throws IOException {
        Path root = Files.createDirectories(tmp.resolve("extroot"));
        Path jar = Files.createFile(root.resolve("dep.jar"));
        List<Diagnostic> sink = new ArrayList<>();
        ExternalRootGuard guard = ExternalRootGuard.create(null, List.of(root.toString()), GEN, sink::add);
        assertThat(guard.admit(jar)).isTrue();
        assertThat(denied(sink)).isFalse();
    }

    // Row: projectRoot == null, relative or non-existent → DENY
    @Test
    void rowNullProjectRelativeOrMissingDenies(@TempDir Path tmp) throws IOException {
        Path root = Files.createDirectories(tmp.resolve("extroot"));
        List<Diagnostic> sink = new ArrayList<>();
        ExternalRootGuard guard = ExternalRootGuard.create(null, List.of(root.toString()), GEN, sink::add);
        assertThat(guard.admit(Path.of("rel/dep.jar"))).isFalse();
        assertThat(guard.admit(root.resolve("absent.jar"))).isFalse();
        assertThat(denied(sink)).isTrue();
    }
}
