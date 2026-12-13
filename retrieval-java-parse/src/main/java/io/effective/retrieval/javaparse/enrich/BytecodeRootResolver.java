package io.effective.retrieval.javaparse.enrich;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.javaparse.JavaParseDiagnosticCodes;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Feature 241 (FR-018, contracts/enricher-spi.md): bounded discovery of the bytecode roots the ASM
 * enricher reads. Roots are either supplied explicitly (P3 profile knobs) or auto-discovered by a
 * BOUNDED walk for the well-known compiled-output directories ({@code target/classes},
 * {@code build/classes}, {@code WEB-INF/classes}) and dependency jars. Unbounded filesystem scans are
 * forbidden: the walk is depth-limited and the total root count is capped, emitting
 * {@code java.parse.asm.roots-capped} when the cap is hit.
 *
 * <p>Roots carry a {@link RootKind} precedence: compiled-dir &gt; exploded-archive ({@code WEB-INF/classes})
 * &gt; jar. When the same class FQN exists in more than one root, the higher-precedence root wins and a
 * {@code java.parse.asm.root-collision} diagnostic is emitted.
 */
public class BytecodeRootResolver {

    /** Maximum number of bytecode roots considered per run (FR-018 bound). */
    static final int DEFAULT_ROOT_CAP = 256;
    /** Maximum directory depth walked when auto-discovering compiled-output dirs / jars. */
    static final int MAX_WALK_DEPTH = 12;

    private final int rootCap;

    public BytecodeRootResolver() {
        this(DEFAULT_ROOT_CAP);
    }

    BytecodeRootResolver(int rootCap) {
        this.rootCap = rootCap;
    }

    /** The kind of a bytecode root, in descending precedence order. */
    public enum RootKind {
        COMPILED_DIR,
        EXPLODED_ARCHIVE,
        JAR
    }

    /**
     * One discovered bytecode root: a directory or jar, with its precedence kind and (for an
     * auto-discovered directory) the matched layout token (feature 286, FR-004). {@code layout} is
     * {@code null} for explicit (profile-declared) roots and for jars, where it is not surfaced.
     */
    public record Root(Path path, RootKind kind, String layout) {
        public Root {
            path = path.toAbsolutePath().normalize();
        }

        public Root(Path path, RootKind kind) {
            this(path, kind, null);
        }
    }

    /**
     * Resolve the bytecode roots for {@code projectRoot}. When {@code explicitRoots}/{@code explicitJars}
     * are non-empty they are used verbatim (no auto-discovery); otherwise a bounded auto-discovery runs.
     * Roots are returned in precedence order (compiled-dir, exploded-archive, jar), de-duplicated, and
     * capped. Diagnostics (roots-capped) are emitted via {@code diagnosticSink}.
     */
    public List<Root> resolve(Path projectRoot, List<Path> explicitRoots, List<Path> explicitJars,
            String generationId, Consumer<Diagnostic> diagnosticSink) {
        List<Root> discovered = new ArrayList<>();
        if ((explicitRoots != null && !explicitRoots.isEmpty())
                || (explicitJars != null && !explicitJars.isEmpty())) {
            if (explicitRoots != null) {
                for (Path root : explicitRoots) {
                    discovered.add(new Root(root, classifyDir(root)));
                }
            }
            if (explicitJars != null) {
                for (Path jar : explicitJars) {
                    discovered.add(new Root(jar, RootKind.JAR));
                }
            }
        } else {
            discovered.addAll(discoverRoots(projectRoot));
        }
        return cap(dedupe(discovered), generationId, diagnosticSink);
    }

    private RootKind classifyDir(Path dir) {
        return dir.toString().contains("WEB-INF") ? RootKind.EXPLODED_ARCHIVE : RootKind.COMPILED_DIR;
    }

    /**
     * Feature 286 (FR-002): the bounded in-tree auto-discovery walk, exposed so the ASM enricher seam can
     * route each candidate through {@code ExternalRootGuard.admit(...)} and label a per-root INFO before
     * merging with any profile-declared roots (FR-003/FR-004). This is the SINGLE matcher entry point:
     * {@link #resolve} delegates here for its auto-discover branch, so a resolver-only caller and the
     * enricher seam cannot drift.
     */
    public List<Root> discoverRoots(Path projectRoot) {
        List<Root> roots = new ArrayList<>();
        if (projectRoot == null || !Files.isDirectory(projectRoot)) {
            return roots;
        }
        try (Stream<Path> stream = Files.walk(projectRoot, MAX_WALK_DEPTH)) {
            stream.forEach(path -> {
                if (Files.isDirectory(path)) {
                    Layout layout = matchLayout(path);
                    if (layout != null) {
                        roots.add(new Root(path, layout.kind, layout.token));
                    }
                } else if (path.toString().endsWith(".jar")) {
                    roots.add(new Root(path, RootKind.JAR));
                }
            });
        } catch (IOException ex) {
            // A walk failure must not break the run: return whatever was discovered before the failure.
            return roots;
        }
        return roots;
    }

    /** One matched compiled-output/exploded-archive layout: its precedence kind + stable label token. */
    private record Layout(RootKind kind, String token) {
    }

    /**
     * Feature 286 (FR-002): the compiled-output layout matcher set. `target/classes` / `build/classes` /
     * `WEB-INF/classes` are the pre-feature matches; `target/test-classes` (Maven test output),
     * `out/production` (IntelliJ main), and `out/test` (IntelliJ test) are added. A directory not matching
     * one of these parent/leaf shapes (e.g. {@code out/bin}, {@code random/classes}) is not a root.
     */
    private static Layout matchLayout(Path path) {
        if (endsWith(path, "target", "classes")) {
            return new Layout(RootKind.COMPILED_DIR, "target/classes");
        }
        if (endsWith(path, "target", "test-classes")) {
            return new Layout(RootKind.COMPILED_DIR, "target/test-classes");
        }
        if (endsWith(path, "build", "classes")) {
            return new Layout(RootKind.COMPILED_DIR, "build/classes");
        }
        if (endsWith(path, "out", "production")) {
            return new Layout(RootKind.COMPILED_DIR, "out/production");
        }
        if (endsWith(path, "out", "test")) {
            return new Layout(RootKind.COMPILED_DIR, "out/test");
        }
        if (endsWith(path, "WEB-INF", "classes")) {
            return new Layout(RootKind.EXPLODED_ARCHIVE, "WEB-INF/classes");
        }
        return null;
    }

    private static boolean endsWith(Path path, String parent, String leaf) {
        Path fileName = path.getFileName();
        Path parentName = path.getParent() == null ? null : path.getParent().getFileName();
        return fileName != null && leaf.equals(fileName.toString())
                && parentName != null && parent.equals(parentName.toString());
    }

    /** De-duplicate by absolute path, keeping the highest-precedence kind, then sort by precedence+path. */
    private List<Root> dedupe(List<Root> roots) {
        Map<Path, Root> byPath = new LinkedHashMap<>();
        for (Root root : roots) {
            byPath.merge(root.path(), root, (existing, incoming) ->
                    existing.kind().ordinal() <= incoming.kind().ordinal() ? existing : incoming);
        }
        return byPath.values().stream()
                .sorted(Comparator.comparingInt((Root r) -> r.kind().ordinal())
                        .thenComparing(r -> r.path().toString()))
                .toList();
    }

    private List<Root> cap(List<Root> roots, String generationId, Consumer<Diagnostic> diagnosticSink) {
        if (roots.size() <= rootCap) {
            return roots;
        }
        diagnosticSink.accept(new Diagnostic(JavaParseDiagnosticCodes.ASM_ROOTS_CAPPED, DiagnosticSeverity.INFO,
                "Bytecode-root discovery hit the cap of " + rootCap + " roots; extra roots are ignored.",
                List.of(), "retrieval-profile.yml", List.of(),
                "Narrow bytecodeRoots/dependencyJars or reduce the project layout.",
                generationId, JavaParseDiagnosticCodes.PRODUCER,
                Map.of("cap", rootCap, "seen", roots.size())));
        return roots.subList(0, rootCap);
    }
}
