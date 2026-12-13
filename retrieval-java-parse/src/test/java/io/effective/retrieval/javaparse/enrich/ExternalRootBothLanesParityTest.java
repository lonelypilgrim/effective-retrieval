package io.effective.retrieval.javaparse.enrich;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.javaparse.JavaParseDiagnosticCodes;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 260 (T043/FR-006/I3) — BOTH-LANES PARITY. The SAME denied jar is rejected IDENTICALLY by the
 * ASM lane (via {@link AsmBytecodeEnricher#resolvePaths} with the shared guard) and by the symbol-solver
 * lane (which filters {@code dependencyJars} via {@code stream().filter(guard::admit)} in
 * {@code JavaCallLinkExtractor}). A single shared {@link ExternalRootGuard} owns the rule, so the two
 * cannot diverge: same decision, same {@code external_root_denied} code, neither lane opens the jar.
 */
class ExternalRootBothLanesParityTest {

    private static final String GEN = "gen-1";

    @Test
    void sameOutOfTreeJarIsDeniedIdenticallyByBothLanes(@TempDir Path tmp) throws IOException {
        Path project = Files.createDirectories(tmp.resolve("project"));
        Path declared = Files.createDirectories(tmp.resolve("declared"));
        Path outside = Files.createFile(
                Files.createDirectories(tmp.resolve("outside")).resolve("dep.jar"));

        // ASM lane: resolvePaths routes the jar through the shared guard.
        List<Diagnostic> asmSink = new ArrayList<>();
        ExternalRootGuard asmGuard = ExternalRootGuard.create(project, List.of(declared.toString()), GEN, asmSink::add);
        List<Path> asmResolved = AsmBytecodeEnricher.resolvePaths(project,
                List.of(outside.toString()), asmGuard, AsmBytecodeEnricher::realExpandForTest);

        // Symbol-solver lane: the extractor filters discovered dependencyJars with the SAME guard contract.
        List<Diagnostic> ssSink = new ArrayList<>();
        ExternalRootGuard ssGuard = ExternalRootGuard.create(project, List.of(declared.toString()), GEN, ssSink::add);
        List<Path> ssAdmitted = List.of(outside).stream().filter(ssGuard::admit).toList();

        // Parity: both lanes drop the jar, both emit exactly the same denial code.
        assertThat(asmResolved).isEmpty();
        assertThat(ssAdmitted).isEmpty();
        assertThat(denials(asmSink)).hasSize(1);
        assertThat(denials(ssSink)).hasSize(1);
        assertThat(denials(asmSink).get(0).code()).isEqualTo(denials(ssSink).get(0).code());
        assertThat(denials(asmSink).get(0).details().get("path"))
                .isEqualTo(denials(ssSink).get(0).details().get("path"));
    }

    @Test
    void sameUnderRootJarIsAdmittedIdenticallyByBothLanes(@TempDir Path tmp) throws IOException {
        Path project = Files.createDirectories(tmp.resolve("project"));
        Path declared = Files.createDirectories(tmp.resolve("declared"));
        Path underRoot = Files.createFile(declared.resolve("dep.jar"));

        List<Diagnostic> asmSink = new ArrayList<>();
        ExternalRootGuard asmGuard = ExternalRootGuard.create(project, List.of(declared.toString()), GEN, asmSink::add);
        List<Path> asmResolved = AsmBytecodeEnricher.resolvePaths(project,
                List.of(underRoot.toString()), asmGuard, AsmBytecodeEnricher::realExpandForTest);

        List<Diagnostic> ssSink = new ArrayList<>();
        ExternalRootGuard ssGuard = ExternalRootGuard.create(project, List.of(declared.toString()), GEN, ssSink::add);
        List<Path> ssAdmitted = List.of(underRoot).stream().filter(ssGuard::admit).toList();

        assertThat(asmResolved).containsExactly(underRoot);
        assertThat(ssAdmitted).containsExactly(underRoot);
        assertThat(denials(asmSink)).isEmpty();
        assertThat(denials(ssSink)).isEmpty();
    }

    private List<Diagnostic> denials(List<Diagnostic> sink) {
        return sink.stream().filter(d -> JavaParseDiagnosticCodes.EXTERNAL_ROOT_DENIED.equals(d.code())).toList();
    }
}
