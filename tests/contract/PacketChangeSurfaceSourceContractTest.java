package contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/**
 * Feature 396 (ROADMAP #301) — contract C12: {@code RelatedContextAssembler.maybeChangeSurface}
 * declares no parameter its body does not read.
 *
 * <p>This is a source scan because the defect it guards is invisible to every other kind of test. The
 * method carried a {@code boolean isTop} parameter from feature 180 — the call site computed it
 * correctly, the name stated the rule, and <b>the body never read it</b>. Nothing failed. The port was
 * called once per method resource for four years, 368 times over the 1,044-row reference run, and
 * those 44 packets spent 86.0 % of that run's query time.
 *
 * <p>An unread parameter is a rule the signature claims and the code does not apply. The only way to
 * catch it is to look.
 */
class PacketChangeSurfaceSourceContractTest {

    private static final String RELATIVE =
            "retrieval-core-runtime/src/main/java/io/effective/retrieval/core/runtime/context/"
                    + "RelatedContextAssembler.java";

    private static String source() throws Exception {
        Path repo = Path.of("..").toRealPath();
        Path file = repo.resolve(RELATIVE);
        assertThat(Files.exists(file)).as("the assembler is at %s", file).isTrue();
        return Files.readString(file);
    }

    /** The declaration and body of {@code maybeChangeSurface}, from the opening brace to its match. */
    private static String[] methodSignatureAndBody(String src) {
        int declaration = src.indexOf("private Object maybeChangeSurface(");
        assertThat(declaration).as("maybeChangeSurface is declared exactly once").isNotNegative();
        assertThat(src.indexOf("private Object maybeChangeSurface(", declaration + 1))
                .as("and not twice").isNegative();

        int open = src.indexOf('{', declaration);
        int depth = 0;
        int close = open;
        for (int i = open; i < src.length(); i++) {
            char c = src.charAt(i);
            if (c == '{') {
                depth++;
            } else if (c == '}') {
                depth--;
                if (depth == 0) {
                    close = i;
                    break;
                }
            }
        }
        // Comments are STRIPPED from the body before it is scanned: a parameter mentioned only in a
        // javadoc or a `// isTop` note is not read by the code, and a scan that accepted one would pass
        // on exactly the defect this contract exists to catch.
        String body = src.substring(open, close + 1)
                .replaceAll("(?s)/\\*.*?\\*/", "")
                .replaceAll("//[^\n]*", "");
        return new String[] {src.substring(declaration, open), body};
    }

    private static List<String> parameterNames(String signature) {
        String inside = signature.substring(signature.indexOf('(') + 1, signature.lastIndexOf(')'));
        List<String> names = new ArrayList<>();
        for (String part : inside.split(",")) {
            String trimmed = part.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            names.add(trimmed.substring(trimmed.lastIndexOf(' ') + 1));
        }
        return names;
    }

    @Test
    void maybeChangeSurfaceReadsEveryParameterItDeclares() throws Exception {
        String[] parts = methodSignatureAndBody(source());
        List<String> parameters = parameterNames(parts[0]);
        String body = parts[1];

        assertThat(parameters).as("the method still takes parameters at all").isNotEmpty();
        for (String parameter : parameters) {
            Matcher uses = Pattern.compile("\\b" + Pattern.quote(parameter) + "\\b").matcher(body);
            assertThat(uses.find())
                    .as("parameter `%s` is declared by maybeChangeSurface and never read in its body — "
                            + "that is the defect ROADMAP #301 was closed on, in the same method",
                            parameter)
                    .isTrue();
        }
    }

    @Test
    void theRankOneTestIsInTheMethodAndNotOnlyAtTheCallSite() throws Exception {
        String[] parts = methodSignatureAndBody(source());
        assertThat(parts[0]).as("the parameter that names the rule is still declared")
                .contains("isTop");
        assertThat(parts[1]).as("and the body decides on it")
                .contains("isTop");
    }
}
