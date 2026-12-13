package io.effective.retrieval.size;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 439 (GPH-13, FR-005) — no Java source under the reactor may contain a raw control byte.
 *
 * <p>The audit named one raw NUL; the census found 18 control bytes in 10 production files, every one a
 * separator inside a string or char literal. Their only effect was on tooling: git and grep classify
 * such a file as binary ("Binary file ... matches"), hiding real matches and dropping the file from
 * {@code git diff --numstat}. The values themselves are kept with escapes ({@code \0}, {@code \u001f}),
 * which compile to identical class files.
 *
 * <p>The population is computed, not proxied: a recursive walk from the reactor root over every
 * {@code *.java}, pruning only {@code .git}, {@code .claude} (whole worktree copies), {@code target}
 * build output and {@code node_modules}. That reaches the non-standard {@code tests/} root that
 * {@code retrieval-tests} compiles, nested modules and fixture sources. Allowed bytes are exactly tab,
 * LF, CR and everything from 0x20 up — a scanner cannot judge "legitimate" control bytes, so form feed
 * is forbidden too.
 */
class SourceControlByteGuardTest {
    private static final String ROOT_PROPERTY = "er.reactor.root";
    private static final Set<String> PRUNED = Set.of(".git", ".claude", "target", "node_modules");

    record Offence(String file, int line, int value) {
        @Override
        public String toString() {
            return String.format("%s:%d byte 0x%02X", file, line, value);
        }
    }

    record Scan(List<String> files, List<Offence> offences) { }

    @Test
    void noJavaSourceUnderTheReactorContainsARawControlByte() {
        Scan scan = scan(reactorRoot());

        assertThat(scan.files()).as("the real population must be non-empty").isNotEmpty();
        assertThat(scan.files()).as("the retrieval-tests root tests/ must be in the population")
                .anyMatch(file -> file.startsWith("tests/"));
        assertThat(scan.files()).as("production sources must be in the population")
                .anyMatch(file -> file.startsWith("retrieval-core-runtime/src/main/java/"));
        assertThat(scan.offences())
                .as("raw control bytes in Java sources; write them as escapes (\\0, \\u001f) instead")
                .isEmpty();
    }

    @Test
    void reportsPlantedBytesWithFileAndLineWhereverTheSourceLives(@TempDir Path root) throws IOException {
        write(root.resolve("m/src/main/java/A.java"), "class A {\n  String s = \"a\u0000b\";\n}\n");
        write(root.resolve("tests/T.java"), "class T {\n\n  char c = '\u001f';\n}\n");
        write(root.resolve("parent/child/src/test/java/B.java"), "class B {}\f\n");

        Scan scan = scan(root);

        assertThat(scan.offences()).extracting(Offence::toString).containsExactlyInAnyOrder(
                "m/src/main/java/A.java:2 byte 0x00",
                "tests/T.java:3 byte 0x1F",
                "parent/child/src/test/java/B.java:1 byte 0x0C");
    }

    @Test
    void ignoresPrunedDirectoriesAndAllowedWhitespace(@TempDir Path root) throws IOException {
        write(root.resolve("m/target/generated/G.java"), "class G { String s = \"\u0000\"; }\n");
        write(root.resolve(".claude/worktrees/x/m/src/main/java/W.java"), "class W { String s = \"\u0000\"; }\n");
        write(root.resolve(".git/objects/O.java"), "\u0000");
        write(root.resolve("node_modules/pkg/N.java"), "\u0000");
        write(root.resolve("m/src/main/java/Ok.java"), "class Ok {\r\n\tint x;\r\n}\n");
        write(root.resolve("m/src/main/java/notes.txt"), "\u0000 not a java source\n");

        Scan scan = scan(root);

        assertThat(scan.offences()).isEmpty();
        assertThat(scan.files()).containsExactly("m/src/main/java/Ok.java");
    }

    static Scan scan(Path root) {
        List<String> files = new ArrayList<>();
        List<Offence> offences = new ArrayList<>();
        try {
            Files.walkFileTree(root, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path dir, BasicFileAttributes attrs) {
                    return !dir.equals(root) && PRUNED.contains(dir.getFileName().toString())
                            ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                    if (attrs.isRegularFile() && file.getFileName().toString().endsWith(".java")) {
                        String relative = root.relativize(file).toString().replace('\\', '/');
                        files.add(relative);
                        scanFile(relative, Files.readAllBytes(file), offences);
                    }
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            throw new UncheckedIOException("walking " + root, e);
        }
        files.sort(null);
        return new Scan(files, offences);
    }

    private static void scanFile(String relative, byte[] bytes, List<Offence> offences) {
        int line = 1;
        for (byte raw : bytes) {
            int value = raw & 0xFF;
            if (value == '\n') {
                line++;
            } else if (value < 0x20 && value != '\t' && value != '\r') {
                offences.add(new Offence(relative, line, value));
            }
        }
    }

    private static void write(Path file, String content) throws IOException {
        Files.createDirectories(file.getParent());
        Files.writeString(file, content);
    }

    private static Path reactorRoot() {
        String configured = System.getProperty(ROOT_PROPERTY);
        if (configured == null || configured.isBlank()) {
            throw new IllegalStateException(Markers.CANNOT_MEASURE
                    + " reactor root unknown: system property '" + ROOT_PROPERTY + "' is unset.");
        }
        return Path.of(configured).normalize();
    }
}
