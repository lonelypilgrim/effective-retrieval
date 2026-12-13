package io.effective.retrieval.javaparse.enrich;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.javaparse.JavaParseDiagnosticCodes;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.DisabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 260 — Phase 1 SECURITY NEGATIVE CONTROLS (T010–T020, T019b) at the {@link ExternalRootGuard}
 * unit level. These are the RED gates BEFORE T030 implements the real algorithm (T009's admit-all stub
 * makes them fail). Every DENY asserts the exact namespaced diagnostic code + the boolean decision; the
 * guard is PURE (it never opens a candidate), so the non-open invariant (I2) is structural at this layer
 * — the enricher-level spy tests (T041b/T041c) assert no enumeration through the wiring.
 *
 * <p>Each test: SETUP (on-disk roots/jars/symlinks) → ACTION (build guard, admit) → VERIFY (decision +
 * exact diagnostic, exact reason payload). No vague assertions (TQ-003/004).
 */
class ExternalRootGuardDenyTest {

    private static final String GEN = "gen-1";

    private ExternalRootGuard guard(Path projectRoot, List<String> roots, List<Diagnostic> sink) {
        return ExternalRootGuard.create(projectRoot, roots, GEN, sink::add);
    }

    private List<Diagnostic> denials(List<Diagnostic> sink) {
        return sink.stream().filter(d -> JavaParseDiagnosticCodes.EXTERNAL_ROOT_DENIED.equals(d.code())).toList();
    }

    // ---- T010: absolute jar NOT under any declared root -----------------------------------------
    @Test
    void absoluteJarNotUnderAnyDeclaredRootIsDenied(@TempDir Path tmp) throws IOException {
        Path root = Files.createDirectories(tmp.resolve("extroot"));
        Path outside = Files.createFile(Files.createDirectories(tmp.resolve("elsewhere")).resolve("dep.jar"));
        Path project = Files.createDirectories(tmp.resolve("project"));
        List<Diagnostic> sink = new ArrayList<>();

        ExternalRootGuard g = guard(project, List.of(root.toString()), sink);
        boolean admitted = g.admit(outside);

        assertThat(admitted).isFalse();
        assertThat(denials(sink)).hasSize(1);
        Diagnostic d = denials(sink).get(0);
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(d.producer()).isEqualTo(JavaParseDiagnosticCodes.PRODUCER);
        assertThat(d.details()).containsEntry("path", outside.toString());
    }

    // ---- T011: relative ../../etc/x.jar escaping projectRoot, no covering root -------------------
    @Test
    void relativeDotDotEscapeWithNoCoveringRootIsDenied(@TempDir Path tmp) throws IOException {
        Path project = Files.createDirectories(tmp.resolve("project"));
        Path secret = Files.createDirectories(tmp.resolve("etc"));
        Files.createFile(secret.resolve("x.jar"));
        List<Diagnostic> sink = new ArrayList<>();

        // relative "../etc/x.jar" from project resolves to tmp/etc/x.jar (outside project), no root covers it.
        ExternalRootGuard g = guard(project, List.of(), sink);
        boolean admitted = g.admit(Path.of("../etc/x.jar"));

        assertThat(admitted).isFalse();
        assertThat(denials(sink)).hasSize(1);
    }

    // ---- T012 [POST-T030]: ..-reentrant under declared root → ADMIT -----------------------------
    @Test
    void dotDotReentrantUnderDeclaredRootIsAdmitted(@TempDir Path tmp) throws IOException {
        Path root = Files.createDirectories(tmp.resolve("extroot"));
        Files.createDirectories(root.resolve("a"));
        Path b = Files.createDirectories(root.resolve("b"));
        Files.createFile(b.resolve("x.jar"));
        Path project = Files.createDirectories(tmp.resolve("project"));
        List<Diagnostic> sink = new ArrayList<>();

        // <root>/a/../b/x.jar normalizes/canonicalizes back UNDER the root.
        Path reentrant = root.resolve("a").resolve("..").resolve("b").resolve("x.jar");
        ExternalRootGuard g = guard(project, List.of(root.toString()), sink);

        assertThat(g.admit(reentrant)).isTrue();
        assertThat(denials(sink)).isEmpty();
    }

    // ---- T013: symlink inside declared root → target OUTSIDE → deny -----------------------------
    @Test
    @DisabledOnOs(OS.WINDOWS)
    void symlinkInsideRootResolvingOutsideIsDenied(@TempDir Path tmp) throws IOException {
        Path root = Files.createDirectories(tmp.resolve("extroot"));
        Path outsideDir = Files.createDirectories(tmp.resolve("outside"));
        Path realTarget = Files.createFile(outsideDir.resolve("dep.jar"));
        Path link = root.resolve("link.jar");
        Files.createSymbolicLink(link, realTarget);
        Path project = Files.createDirectories(tmp.resolve("project"));
        List<Diagnostic> sink = new ArrayList<>();

        ExternalRootGuard g = guard(project, List.of(root.toString()), sink);
        boolean admitted = g.admit(link);

        assertThat(admitted).isFalse();
        assertThat(denials(sink)).hasSize(1);
    }

    // ---- T014: non-existent absolute entry → deny before any open ------------------------------
    @Test
    void nonExistentAbsoluteEntryIsDenied(@TempDir Path tmp) throws IOException {
        Path root = Files.createDirectories(tmp.resolve("extroot"));
        Path project = Files.createDirectories(tmp.resolve("project"));
        Path absent = root.resolve("never-created.jar"); // absolute, under root lexically, but missing
        List<Diagnostic> sink = new ArrayList<>();

        ExternalRootGuard g = guard(project, List.of(root.toString()), sink);
        boolean admitted = g.admit(absent);

        // A5: containment cannot be PROVEN for a missing out-of-tree candidate (toRealPath fails) → deny.
        assertThat(admitted).isFalse();
        assertThat(denials(sink)).hasSize(1);
    }

    // ---- T018 + T019b: declared-root validation table ------------------------------------------
    @Test
    void relativeDeclaredRootIsUnusableNotAbsolute(@TempDir Path tmp) {
        List<Diagnostic> sink = new ArrayList<>();
        guard(tmp, List.of("relative/root"), sink);
        Diagnostic d = single(sink, JavaParseDiagnosticCodes.EXTERNAL_ROOT_UNUSABLE);
        assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN);
        assertThat(d.details()).containsEntry("reason", "NOT_ABSOLUTE");
    }

    @Test
    void missingDeclaredRootIsUnusableMissing(@TempDir Path tmp) {
        List<Diagnostic> sink = new ArrayList<>();
        guard(tmp, List.of(tmp.resolve("nope").toString()), sink);
        Diagnostic d = single(sink, JavaParseDiagnosticCodes.EXTERNAL_ROOT_UNUSABLE);
        assertThat(d.details()).containsEntry("reason", "MISSING");
    }

    @Test
    void fileDeclaredRootIsUnusableNotADirectory(@TempDir Path tmp) throws IOException {
        Path file = Files.createFile(tmp.resolve("a-file"));
        List<Diagnostic> sink = new ArrayList<>();
        guard(tmp, List.of(file.toString()), sink);
        Diagnostic d = single(sink, JavaParseDiagnosticCodes.EXTERNAL_ROOT_UNUSABLE);
        assertThat(d.details()).containsEntry("reason", "NOT_A_DIRECTORY");
    }

    @Test
    void validationNeverThrowsAndContinuesWithSurvivingRoots(@TempDir Path tmp) throws IOException {
        Path good = Files.createDirectories(tmp.resolve("good"));
        Path goodJar = Files.createFile(good.resolve("dep.jar"));
        Path project = Files.createDirectories(tmp.resolve("project"));
        List<Diagnostic> sink = new ArrayList<>();

        // One bad (missing) + one good root: validation drops the bad, keeps the good.
        ExternalRootGuard g = guard(project,
                List.of(tmp.resolve("missing").toString(), good.toString()), sink);

        assertThat(g.admit(goodJar)).isTrue();        // surviving root still admits
        assertThat(g.admittedRootCount()).isEqualTo(1);
        assertThat(g.droppedRootCount()).isEqualTo(1);
    }

    // ---- T019: Path.startsWith element boundary (no string-prefix false admit) ------------------
    @Test
    void siblingRootWithStringPrefixIsNotAdmitted(@TempDir Path tmp) throws IOException {
        Path root = Files.createDirectories(tmp.resolve("root"));
        // sibling dir "rootX" shares a string prefix with "root" but is NOT under it.
        Path siblingDir = Files.createDirectories(tmp.resolve("rootX"));
        Path jar = Files.createFile(siblingDir.resolve("dep.jar"));
        Path project = Files.createDirectories(tmp.resolve("project"));
        List<Diagnostic> sink = new ArrayList<>();

        ExternalRootGuard g = guard(project, List.of(root.toString()), sink);

        assertThat(g.admit(jar)).isFalse();
        assertThat(denials(sink)).hasSize(1);
    }

    // ---- T019b: overlapping declared roots → admit once ---------------------------------------
    @Test
    void candidateUnderTwoOverlappingRootsIsAdmittedOnce(@TempDir Path tmp) throws IOException {
        Path outer = Files.createDirectories(tmp.resolve("outer"));
        Path inner = Files.createDirectories(outer.resolve("inner"));
        Path jar = Files.createFile(inner.resolve("dep.jar"));
        Path project = Files.createDirectories(tmp.resolve("project"));
        List<Diagnostic> sink = new ArrayList<>();

        // jar is under BOTH outer and outer/inner; both declared.
        ExternalRootGuard g = guard(project, List.of(outer.toString(), inner.toString()), sink);

        assertThat(g.admit(jar)).isTrue();
        assertThat(denials(sink)).isEmpty();
        assertThat(g.admittedRootCount()).isEqualTo(2); // both valid roots
    }

    // ---- T015: glob base OUT of gate → admitGlobBase denies, no expansion ----------------------
    @Test
    void globBaseOutOfGateIsDeniedAtBaseCheck(@TempDir Path tmp) throws IOException {
        Path root = Files.createDirectories(tmp.resolve("extroot"));
        Path outside = Files.createDirectories(tmp.resolve("outside"));
        Files.createFile(outside.resolve("a.jar"));
        Path project = Files.createDirectories(tmp.resolve("project"));
        List<Diagnostic> sink = new ArrayList<>();

        ExternalRootGuard g = guard(project, List.of(root.toString()), sink);
        // glob base is tmp/outside, out of gate → deny at base.
        boolean baseOk = g.admitGlobBase(outside.resolve("*.jar"));

        assertThat(baseOk).isFalse();
        assertThat(denials(sink)).hasSize(1);
    }

    // ---- T017: projectRoot == null branch -----------------------------------------------------
    @Test
    void nullProjectRootAdmitsAbsoluteUnderDeclaredRoot(@TempDir Path tmp) throws IOException {
        Path root = Files.createDirectories(tmp.resolve("extroot"));
        Path jar = Files.createFile(root.resolve("dep.jar"));
        List<Diagnostic> sink = new ArrayList<>();

        ExternalRootGuard g = guard(null, List.of(root.toString()), sink);

        assertThat(g.admit(jar)).isTrue();
        assertThat(denials(sink)).isEmpty();
    }

    @Test
    void nullProjectRootDeniesRelativeAndNonExistent(@TempDir Path tmp) throws IOException {
        Path root = Files.createDirectories(tmp.resolve("extroot"));
        List<Diagnostic> sink = new ArrayList<>();

        ExternalRootGuard g = guard(null, List.of(root.toString()), sink);

        assertThat(g.admit(Path.of("lib/rel.jar"))).isFalse();         // relative, unresolvable
        assertThat(g.admit(root.resolve("absent.jar"))).isFalse();      // absolute, missing
        assertThat(denials(sink)).hasSize(2);
    }

    // ---- T020: projectRoot.toRealPath() failure → declared-root-only fallback, no throw ---------
    @Test
    void missingProjectRootFallsBackToDeclaredRootOnly(@TempDir Path tmp) throws IOException {
        Path root = Files.createDirectories(tmp.resolve("extroot"));
        Path jar = Files.createFile(root.resolve("dep.jar"));
        Path outside = Files.createFile(Files.createDirectories(tmp.resolve("outside")).resolve("o.jar"));
        Path missingProject = tmp.resolve("project-does-not-exist"); // toRealPath() will fail
        List<Diagnostic> sink = new ArrayList<>();

        ExternalRootGuard g = guard(missingProject, List.of(root.toString()), sink);

        // Under a declared root → still admitted (declared-root containment survives).
        assertThat(g.admit(jar)).isTrue();
        // Not under any declared root → denied, no throw.
        assertThat(g.admit(outside)).isFalse();
    }

    private Diagnostic single(List<Diagnostic> sink, String code) {
        List<Diagnostic> matching = sink.stream().filter(d -> code.equals(d.code())).toList();
        assertThat(matching).as("exactly one %s", code).hasSize(1);
        return matching.get(0);
    }
}
