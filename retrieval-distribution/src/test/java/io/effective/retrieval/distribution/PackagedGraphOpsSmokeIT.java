package io.effective.retrieval.distribution;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 291 (T1.3) — a packaged-jar smoke test for graph ops. A maven-failsafe integration test (the
 * {@code IT} suffix keeps surefire from double-running it) that drives {@code impact} and {@code
 * traverse} through the ACTUAL shaded {@code retrieval-distribution} jar, launched as a real OS
 * subprocess ({@link SubprocessRunner}), so a {@code NoClassDefFoundError:
 * io/effective/retrieval/core/api/model/Link} CLASS of packaging regression fails CI.
 *
 * <p><b>Honesty invariant:</b> a graph op executed through the packaged jar MUST return EITHER a real,
 * well-formed result OR a real, surfaced error — NEVER a silent empty caused by a {@link LinkageError}
 * (e.g. {@code NoClassDefFoundError}) at runtime. Both regression shapes are covered: an UNCAUGHT linkage
 * error (non-zero exit + a matching signature on stderr) and a CAUGHT-AND-SWALLOWED one (exit 0 but an
 * empty envelope — the guaranteed edge below means a healthy jar MUST return content, so an empty result
 * can only be a packaging regression).
 *
 * <p><b>Feature 343 amended that last clause, and the amendment is the interesting part.</b> "An empty
 * result can only be a packaging regression" stopped being true the moment a default walk gained the
 * right to exclude an edge: this fixture's single {@code calls} edge is a declaring-class fallback
 * ({@code may}), which the 343 default {@code impact} walk correctly drops, so a perfectly healthy jar
 * began returning an empty blast radius. The impact invocation below therefore names the posture in
 * which its guaranteed edge exists ({@code --include-may}); see the comment at that call. The invariant
 * itself is unchanged — under the posture it asks for, a healthy jar MUST return content.
 *
 * <p><b>Isolation is a real subprocess</b> ({@code java -jar <jar> <verb>…}), never an in-JVM {@code
 * URLClassLoader}: only a real {@code -jar} launch exercises the served {@code Main-Class} dispatch
 * ({@code EffectiveRetrievalMain}), the shade-merged {@code META-INF/services}, and the EXACT packaged
 * classpath. A {@code URLClassLoader} was rejected because it can falsely PASS by leaking reactor
 * classes through parent delegation, masking the very packaging gap this test exists to catch.
 *
 * <p><b>Fixture (T001-confirmed, 2026-07-04):</b> an inline 2-file corpus under {@code
 * src/main/java/app/} (NOT bare {@code app/} at the project root — the CLI {@code index} path runs full
 * profile auto-detection, which needs the conventional Maven source-root layout to discover the files;
 * a bare-root corpus indexed 0 artifacts when probed live). {@code Service.run()} calls {@code
 * Repo.save()}, yielding the deterministic ids {@code java.class:app.Service} / {@code
 * java.class:app.Repo} and a real {@code calls} edge, confirmed live: {@code impact
 * java.class:app.Repo} returns {@code impacted} containing {@code java.class:app.Service} (reverse/
 * upstream impact — the default, no {@code --direction} flag exists on {@code impact}); {@code traverse
 * java.class:app.Service java.class:app.Repo --direction forward} returns exactly one path whose {@code
 * artifactIds} starts at {@code java.class:app.Service} and ends at {@code java.class:app.Repo}.
 *
 * <p><b>Negative-control (proof-of-teeth) — documented MANUAL recipe, NOT committed</b> (run once during
 * implementation, 2026-07-04, then reverted):
 * <ol>
 *   <li>Temporarily add a shade {@code <filter>} to {@code retrieval-distribution/pom.xml} excluding
 *       {@code io/effective/retrieval/core/api/model/Link.class} from the {@code retrieval-core-api}
 *       artifact.</li>
 *   <li>Run {@code ./mvnw -pl retrieval-distribution clean verify}.</li>
 *   <li>VERIFY the build FAILS with this IT surfacing a captured signature containing
 *       {@code NoClassDefFoundError} and {@code model/Link} (triad part 1 if swallowed into an empty
 *       envelope, parts 2/3 if it propagates uncaught).</li>
 *   <li>REVERT the filter — the committed pom carries ONLY the additive failsafe wiring.</li>
 * </ol>
 * This recipe is the Principle III evidence that the guard is live; it is not committed because a
 * committed {@code model/Link} exclusion would break every normal build.
 *
 * <p><b>Captured evidence (run 2026-07-04, AC-009):</b> with the filter applied, {@code ./mvnw -pl
 * retrieval-distribution clean verify} FAILED at the {@code index} subprocess (this IT's own {@code
 * assertHonestExit("index", …)} triad check) with the linkage-error regex matching this captured stderr:
 * <pre>{@code
 * Exception in thread "main" java.lang.NoClassDefFoundError: io/effective/retrieval/core/api/model/Link
 *     at io.effective.retrieval.plugin.java.JavaCallEvidenceFactory.link(JavaCallEvidenceFactory.java:33)
 *     at io.effective.retrieval.plugin.java.JavaCallLinkExtractor.handleResolution(JavaCallLinkExtractor.java:656)
 *     ...
 *     at io.effective.retrieval.cli.JavaRetrievalCli.main(JavaRetrievalCli.java:156)
 *     at io.effective.retrieval.distribution.EffectiveRetrievalMain.main(EffectiveRetrievalMain.java:16)
 * Caused by: java.lang.ClassNotFoundException: io.effective.retrieval.core.api.model.Link
 * }</pre>
 * i.e. the regression surfaced UNCAUGHT during {@code index}'s call-edge minting (needing {@code Link} to
 * build the {@code calls} evidence), not at {@code impact}/{@code traverse} time — confirming the triad's
 * "apply to every op result, including index" design (FR-011) has real teeth on this codebase's actual
 * failure shape. The filter was reverted immediately after this capture.
 */
class PackagedGraphOpsSmokeIT {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String CALLER_ID = "java.class:app.Service";
    private static final String CALLEE_ID = "java.class:app.Repo";

    @Test
    void impactAndTraverseThroughThePackagedJarReturnHonestResults(@TempDir Path project, @TempDir Path commandOutput)
            throws IOException, InterruptedException {
        Path jar = SubprocessRunner.resolveShadedJar(Path.of(System.getProperty("distribution.target.dir")));
        Path javaLauncher = SubprocessRunner.resolveJavaLauncher();
        Map<String, String> env = Map.of("EFFECTIVE_RETRIEVAL_ROOT", project.toAbsolutePath().toString());

        writeCorpus(project);

        // 1. Index once into the shared root (FR-013/FR-014/AC-003).
        SubprocessRunner.Result indexResult = SubprocessRunner.run(javaLauncher, jar, env,
                commandOutput.resolve("index.out"), commandOutput.resolve("index.err"),
                "index", project.toAbsolutePath().toString());
        assertHonestExit(indexResult, "index");
        assertThat(project.resolve(".effective-retrieval"))
                .as("index must create the workspace directory")
                .isDirectory();

        // 2. impact <callee> — reverse-impact must surface the caller (AC-004).
        //
        // Feature 343: `--include-may` is REQUIRED here, and the reason is a property of this fixture
        // rather than of the packaged jar. `Repo` declares no constructor and `new Repo().save()` gives
        // the heuristic no typable receiver, so the corpus's ONE `calls` edge is
        // `java.method:app.Service#run() -> java.class:app.Repo` at `declaring-class-fallback` /
        // `targetResolution = may` — verified live against this exact corpus. Feature 343's default
        // `impact` walk excludes `may` hops, so under the default posture this fixture has no dependency
        // edge at all and the blast radius is CORRECTLY empty.
        //
        // The flag is the right fix rather than a fixture rewrite: making the edge `must` would require
        // it to target `java.method:app.Repo#save()` instead of the class, which changes CALLEE_ID and
        // both endpoints of the traverse leg below — i.e. it would rewrite what this IT covers in order
        // to keep a number non-zero. This test's invariant is about PACKAGING, so it names the posture in
        // which its guaranteed edge exists and keeps asserting exactly what it asserted before. As a
        // bonus it now also smoke-tests that the new CLI flag is reachable through the shaded jar.
        SubprocessRunner.Result impactResult = SubprocessRunner.run(javaLauncher, jar, env,
                commandOutput.resolve("impact.out"), commandOutput.resolve("impact.err"),
                "impact", CALLEE_ID, "--include-may", "--format", "json");
        assertHonestExit(impactResult, "impact");
        JsonNode impacted = parseJson(impactResult.stdout(), "impact").path("impacted");
        assertThat(impacted.isArray() && !impacted.isEmpty())
                .as("impact 'impacted' must be a non-empty array; stdout=%s", impactResult.stdout())
                .isTrue();
        assertThat(containsId(impacted, CALLER_ID))
                .as("impact of the callee (%s) must surface the caller %s; stdout=%s",
                        CALLEE_ID, CALLER_ID, impactResult.stdout())
                .isTrue();

        // 3. traverse <caller> <callee> --direction forward — ordered endpoints (AC-005).
        SubprocessRunner.Result traverseResult = SubprocessRunner.run(javaLauncher, jar, env,
                commandOutput.resolve("traverse.out"), commandOutput.resolve("traverse.err"),
                "traverse", CALLER_ID, CALLEE_ID, "--direction", "forward", "--format", "json");
        assertHonestExit(traverseResult, "traverse");
        JsonNode data = parseJson(traverseResult.stdout(), "traverse").path("data");
        assertThat(data.isArray() && !data.isEmpty())
                .as("traverse 'data' must be a non-empty array (>=1 path); stdout=%s", traverseResult.stdout())
                .isTrue();
        assertThat(hasOrderedEndpointPath(data, CALLER_ID, CALLEE_ID))
                .as("traverse must return a path whose artifactIds starts at %s and ends at %s; stdout=%s",
                        CALLER_ID, CALLEE_ID, traverseResult.stdout())
                .isTrue();
    }

    /** FR-010/FR-011 (parts 2 + 3) — no linkage-error signature on either stream, and a clean exit. */
    private void assertHonestExit(SubprocessRunner.Result result, String op) {
        assertThat(result.hasLinkageError())
                .as("%s must not surface a linkage-error signature on stdout/stderr; stdout=%s stderr=%s",
                        op, result.stdout(), result.stderr())
                .isFalse();
        assertThat(result.exitCode())
                .as("%s must exit 0; stdout=%s stderr=%s", op, result.stdout(), result.stderr())
                .isZero();
    }

    private JsonNode parseJson(String stdout, String op) {
        try {
            return JSON.readTree(stdout);
        } catch (IOException ex) {
            throw new AssertionError(op + " stdout did not parse as JSON: " + stdout, ex);
        }
    }

    private boolean containsId(JsonNode refs, String id) {
        for (JsonNode ref : refs) {
            if (id.equals(ref.path("id").asText(null))) {
                return true;
            }
        }
        return false;
    }

    private boolean hasOrderedEndpointPath(JsonNode paths, String fromId, String toId) {
        for (JsonNode path : paths) {
            JsonNode artifactIds = path.path("artifactIds");
            if (artifactIds.isArray() && artifactIds.size() >= 2
                    && fromId.equals(artifactIds.get(0).asText(null))
                    && toId.equals(artifactIds.get(artifactIds.size() - 1).asText(null))) {
                return true;
            }
        }
        return false;
    }

    /**
     * FR-013 (T001-confirmed layout): {@code Service.run()} calls {@code Repo.save()}, written under
     * the conventional {@code src/main/java} Maven source root (required for the CLI's profile
     * auto-detection to discover the files at all).
     */
    private void writeCorpus(Path project) throws IOException {
        Path srcRoot = project.resolve("src/main/java/app");
        Files.createDirectories(srcRoot);
        Files.writeString(srcRoot.resolve("Service.java"),
                "package app;\nclass Service { void run(){ new Repo().save(); } }\n", StandardCharsets.UTF_8);
        Files.writeString(srcRoot.resolve("Repo.java"),
                "package app;\nclass Repo { void save(){} }\n", StandardCharsets.UTF_8);
    }
}
