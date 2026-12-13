package io.effective.retrieval.mcp.golden;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

/**
 * Feature 498 US3 (FR-008) — the committed directories that hold stored tool replies, discovered from the
 * repository root. A missing root FAILS: a renamed directory must not quietly shrink the checked set.
 */
public final class GoldenRoots {

    /** Repository-relative roots. Each is walked recursively for {@code *.json} and {@code *.json.golden}. */
    public static final List<String> ROOTS = List.of(
            "retrieval-mcp/src/test/resources/407",
            "retrieval-mcp/src/test/resources/whynot254",
            "retrieval-mcp/src/test/resources/fixcontext",
            "retrieval-mcp/src/test/resources/uncertainty",
            "retrieval-mcp/src/test/resources/toolDocsParity",
            "retrieval-tests/src/test/resources/384",
            "retrieval-tests/src/test/resources/385",
            "retrieval-tests/src/test/resources/386",
            "retrieval-tests/src/test/resources/golden390",
            "retrieval-tests/src/test/resources/context/335-pre-change-arity20",
            "retrieval-core-runtime/src/test/resources/498/pre498-packet-prompt",
            "tests/fixtures/public-inputs/adapter-goldens",
            "tests/fixtures/public-inputs/er-goldens",
            "tests/fixtures/public-inputs/frozen-payloads");

    /** Single files rather than directories: the core-runtime resource root holds much more than goldens. */
    public static final List<String> FILES = List.of(
            "retrieval-core-runtime/src/test/resources/packet396-pre-change-capture.json",
            "retrieval-core-runtime/src/test/resources/packet396-explicit-intent-modify-pre.json");

    private GoldenRoots() {
    }

    /** The directory holding {@code .specify/} and {@code pom.xml}, walking up from the working directory. */
    public static Path repoRoot() {
        Path p = Path.of("").toAbsolutePath();
        while (p != null) {
            if (Files.isRegularFile(p.resolve("index.sh")) && Files.isRegularFile(p.resolve("pom.xml"))) {
                return p;
            }
            p = p.getParent();
        }
        throw new IllegalStateException("no repository root (.specify/ + pom.xml) above " + Path.of("").toAbsolutePath());
    }

    /** Every golden file under the roots, as sorted repository-relative strings with {@code /} separators. */
    public static List<String> discover(Path repo, List<String> roots, List<String> files) {
        List<String> out = new ArrayList<>();
        for (String r : roots) {
            Path dir = repo.resolve(r);
            if (!Files.isDirectory(dir)) {
                throw new IllegalStateException("golden root is missing: " + r);
            }
            try (Stream<Path> s = Files.walk(dir)) {
                s.filter(Files::isRegularFile)
                        .map(f -> repo.relativize(f).toString().replace('\\', '/'))
                        .filter(n -> n.endsWith(".json") || n.endsWith(".json.golden"))
                        .forEach(out::add);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        for (String f : files) {
            if (!Files.isRegularFile(repo.resolve(f))) {
                throw new IllegalStateException("golden file is missing: " + f);
            }
            out.add(f);
        }
        return out.stream().distinct().sorted().toList();
    }
}
