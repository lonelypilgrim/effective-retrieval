package io.effective.retrieval.javaparse;

import static org.assertj.core.api.Assertions.assertThat;

import com.github.javaparser.ParserConfiguration.LanguageLevel;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.body.VariableDeclarator;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 347 (FR-014) — a file in the 64–128 KiB band must yield the SAME facts as the same file
 * below the band.
 *
 * <p>This is the guard the first final review's Critical needed and this suite did not have. The
 * source branch parsed banded files without the language-level post-processor; that processor
 * carries {@code Java10PostProcessor.varNodeCreator}, so without it a {@code var} local becomes a
 * {@code ClassOrInterfaceType} named {@code "var"} instead of a {@code VarType} — and
 * {@code JavaCallLinkExtractor} branches on {@code isVarType()}, recording the literal type
 * {@code "var"} and losing the call. Banded files are NOT refused, so nothing reported it.
 *
 * <p>The existing range test could not catch a re-strip: it builds its own {@code
 * ParserConfiguration} and never goes through {@link JavaParserBackend}. This one drives the real
 * backend with a real file on each side of the threshold.
 */
class BandParseYieldsTheSameFactsTest {

    private static final long UNCACHE = 64L * 1024;

    private static final String SOURCE_HEAD = """
            package p;

            import java.util.List;

            public class Banded {
                public String pick(List<String> values) {
                    var chosen = values.get(0);
                    return chosen.trim();
                }
            }
            """;

    @Test
    void aVarLocalIsAVarTypeOnBOTHSidesOfTheBandThreshold(@TempDir Path dir) throws IOException {
        Path small = dir.resolve("Small.java");
        Path banded = dir.resolve("Banded.java");
        Files.writeString(small, SOURCE_HEAD);
        Files.writeString(banded, SOURCE_HEAD + "// " + "x".repeat((int) UNCACHE));

        assertThat(Files.size(small)).isLessThan(UNCACHE);
        assertThat(Files.size(banded)).isGreaterThanOrEqualTo(UNCACHE);

        assertThat(varTypeFlag(small))
                .as("below the band, a var local is a VarType — the reference behaviour")
                .isTrue();
        assertThat(varTypeFlag(banded))
                .as("and it must still be one INSIDE the band. If this fails, the band is dropping the "
                        + "language-level post-processor again, and every var local in a 64-128 KiB "
                        + "file silently records the literal type \"var\" — changing calls edges in "
                        + "files the run does not refuse, with no diagnostic anywhere.")
                .isTrue();
    }

    private static boolean varTypeFlag(Path file) throws IOException {
        ParsedUnit parsed = new JavaParserBackend().parse(file, LanguageLevel.JAVA_21, UNCACHE);
        CompilationUnit unit = parsed.compilationUnit().orElseThrow();
        VariableDeclarator declarator = unit.findAll(VariableDeclarator.class).stream()
                .filter(d -> d.getNameAsString().equals("chosen"))
                .findFirst()
                .orElseThrow(() -> new AssertionError("fixture must declare `var chosen`"));
        return declarator.getType().isVarType();
    }
}
