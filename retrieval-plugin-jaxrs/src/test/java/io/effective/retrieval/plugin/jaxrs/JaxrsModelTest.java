package io.effective.retrieval.plugin.jaxrs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Feature 350 — the model records.
 *
 * <p>Small classes, but two of their properties are load-bearing: the signature format is what keeps
 * two mapped overloads from silently merging into one artifact id, and the defensive copies are what
 * keep a caller from mutating a qualification result the census and the extractor both read.
 */
class JaxrsModelTest {

    @Test
    @DisplayName("FR-004 — the signature mirrors java.method's format, parameters included")
    void theSignatureMirrorsJavaMethodFormat() {
        JaxrsDesignatorMethod method = new JaxrsDesignatorMethod("getAccount",
                List.of("UUID", "Boolean", "String"), null, List.of("GET"), "", 1, 2);

        // The artifact id is built from this. Without the parameter list, two mapped overloads
        // produce the SAME id and the indexing coordinator merges them silently — one endpoint
        // simply disappears with nothing reporting it.
        assertThat(method.signature()).isEqualTo("getAccount(UUID,Boolean,String)");
    }

    @Test
    @DisplayName("a no-argument method still renders empty parentheses")
    void aNoArgumentMethodRendersEmptyParentheses() {
        assertThat(new JaxrsDesignatorMethod("list", List.of(), null, List.of("GET"), "", 1, 2)
                .signature()).isEqualTo("list()");
    }

    @Test
    @DisplayName("a generic parameter type is carried through as written")
    void aGenericParameterTypeIsCarriedThroughAsWritten() {
        // Killbill's real handlers take List<String> and friends; erasing or normalising the type
        // text here would make the id disagree with the java.method the bridge has to find.
        assertThat(new JaxrsDesignatorMethod("m", List.of("List<String>", "Map<String,Object>"),
                null, List.of("GET"), "", 1, 2).signature())
                .isEqualTo("m(List<String>,Map<String,Object>)");
    }

    @Test
    @DisplayName("FR-004 / FR-017a — a VARARGS parameter keeps its ellipsis, or the bridge never matches")
    void aVarargsParameterKeepsItsEllipsis() {
        var qualified = JaxrsQualification.qualify(com.github.javaparser.StaticJavaParser.parse("""
                package acme;
                @Path("/r")
                class R { @GET String read(String... ids) { return null; } }
                """));

        // JavaDeclarationArtifactFactory appends "..." for varargs, so java.method's id is
        // `…#read(String...)`. Spelling it `read(String)` here makes the ids differ, and
        // JaxrsHandlerLinkExtractor then skips the bridge with NO diagnostic — a route whose handler
        // is unreachable and nothing saying why. It costs zero endpoints on all eleven measured
        // corpora, which is exactly why no corpus run could have found it.
        assertThat(qualified.roots().getFirst().methods().getFirst().signature())
                .isEqualTo("read(String...)");
    }

    @Test
    @DisplayName("FR-004 — the DIAGNOSTIC signatures spell varargs the same way the artifact id does")
    void theDiagnosticSignaturesSpellVarargsTheSameWayAsTheId() {
        var qualified = JaxrsQualification.qualify(com.github.javaparser.StaticJavaParser.parse("""
                package acme;
                @Path("/r")
                class R {
                    @Path("/{id}/sub") Object locate(String... ids) { return null; }
                    @GET @POST String multi(String... ids) { return null; }
                }
                """));

        // The varargs fix originally lived in TWO places — JaxrsQualification.parameterType, which
        // builds the artifact id, and JaxrsInheritance.signature, which builds these. Only the first
        // had a test, so reverting the second left every test in the feature green while the
        // diagnostics named `locate(String)` and the artifact ids named `multi(String...)` in the
        // same run. There is now one implementation; these assertions are what keep it that way.
        assertThat(qualified.locators()).extracting(JaxrsQualification.Locator::methodSignature)
                .containsExactly("locate(String...)");
        assertThat(qualified.multiDesignatorMethods()).containsExactly("acme.R#multi(String...)");
    }

    @Test
    @DisplayName("FR-010a — a CONFLICT signature also spells varargs consistently")
    void aConflictSignatureAlsoSpellsVarargsConsistently() {
        var qualified = JaxrsQualification.qualify(com.github.javaparser.StaticJavaParser.parse("""
                package acme;
                interface A { @GET @Path("/a") String read(String... ids); }
                interface B { @POST @Path("/b") String read(String... ids); }
                @Path("/r")
                class R implements A, B { public String read(String... ids) { return null; } }
                """));

        assertThat(qualified.conflicts()).singleElement()
                .satisfies(c -> assertThat(c.methodSignature()).isEqualTo("read(String...)"));
    }

    @Test
    @DisplayName("a non-varargs array parameter keeps its brackets and gains no ellipsis")
    void aNonVarargsArrayParameterKeepsItsBrackets() {
        var qualified = JaxrsQualification.qualify(com.github.javaparser.StaticJavaParser.parse("""
                package acme;
                @Path("/r")
                class R { @GET String read(String[] ids) { return null; } }
                """));

        // Without this the varargs test above would pass on an implementation that appended "..."
        // to every array parameter.
        assertThat(qualified.roots().getFirst().methods().getFirst().signature())
                .isEqualTo("read(String[])");
    }

    @Test
    @DisplayName("inheritedFrom defaults to empty rather than null")
    void inheritedFromDefaultsToEmpty() {
        // The value is published as an artifact field; a null would serialise as a missing field and
        // make "declared its own annotations" indistinguishable from "field not written".
        assertThat(new JaxrsDesignatorMethod("m", List.of(), null, List.of("GET"), null, 1, 2)
                .inheritedFrom()).isEmpty();
    }

    @Test
    @DisplayName("the record's lists are defensively copied — a caller cannot mutate a shared result")
    void theRecordsListsAreDefensivelyCopied() {
        List<String> params = new ArrayList<>(List.of("String"));
        JaxrsDesignatorMethod method =
                new JaxrsDesignatorMethod("m", params, null, List.of("GET"), "", 1, 2);
        params.add("int");

        // The census and the extractor read the SAME qualification result. A shared mutable list
        // would let one of them change what the other sees, and FR-001a's agreement check would then
        // be comparing a value against itself after mutation.
        assertThat(method.parameterTypes()).containsExactly("String");
        assertThatThrownBy(() -> method.parameterTypes().add("x"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    @DisplayName("interfaceDeclared agrees with the declaration kind in both directions")
    void interfaceDeclaredAgreesWithTheDeclarationKind() {
        JaxrsRoot iface = new JaxrsRoot("a.B", new JaxrsPathValue.Literal(List.of("/b")),
                JaxrsRoot.Declaration.INTERFACE, 1, 9, List.of());
        JaxrsRoot clazz = new JaxrsRoot("a.C", new JaxrsPathValue.Literal(List.of("/c")),
                JaxrsRoot.Declaration.CLASS, 1, 9, List.of());

        assertThat(iface.interfaceDeclared()).isTrue();
        assertThat(clazz.interfaceDeclared()).isFalse();
    }

    @Test
    @DisplayName("the declaration's fieldValue is the exact string published as rootDeclaration")
    void theDeclarationFieldValueIsTheExactPublishedString() {
        // These two strings are a contract consumers filter on; renaming either silently breaks
        // every query that selects interface-declared roots.
        assertThat(JaxrsRoot.Declaration.CLASS.fieldValue()).isEqualTo("class");
        assertThat(JaxrsRoot.Declaration.INTERFACE.fieldValue()).isEqualTo("interface");
    }

    @Test
    @DisplayName("a root's method list is defensively copied too")
    void aRootsMethodListIsDefensivelyCopied() {
        List<JaxrsDesignatorMethod> methods = new ArrayList<>();
        methods.add(new JaxrsDesignatorMethod("m", List.of(), null, List.of("GET"), "", 1, 2));
        JaxrsRoot root = new JaxrsRoot("a.B", new JaxrsPathValue.Literal(List.of("/b")),
                JaxrsRoot.Declaration.CLASS, 1, 9, methods);
        methods.clear();

        assertThat(root.methods()).hasSize(1);
    }

    @Test
    @DisplayName("Literal copies its template list, so a NotDerivable and a Literal never alias")
    void literalCopiesItsTemplateList() {
        List<String> templates = new ArrayList<>(List.of("/a"));
        JaxrsPathValue.Literal literal = new JaxrsPathValue.Literal(templates);
        templates.add("/b");

        assertThat(literal.templates()).containsExactly("/a");
    }

    @Test
    @DisplayName("Qualified's predicted count sums across ALL roots, not just the first")
    void thePredictedCountSumsAcrossAllRoots() {
        JaxrsDesignatorMethod m = new JaxrsDesignatorMethod("m", List.of(), null, List.of("GET"), "", 1, 2);
        JaxrsQualification.Qualified qualified = new JaxrsQualification.Qualified(
                List.of(new JaxrsRoot("a.A", new JaxrsPathValue.Literal(List.of("/a")),
                                JaxrsRoot.Declaration.CLASS, 1, 9, List.of(m, m)),
                        new JaxrsRoot("a.B", new JaxrsPathValue.Literal(List.of("/b")),
                                JaxrsRoot.Declaration.INTERFACE, 1, 9, List.of(m))),
                List.of(), List.of(), List.of());

        // SC-002 compares this number against what production minted on eight corpora. A sum that
        // silently stopped at the first root would make the criterion pass on any single-root file
        // and fail everywhere else, for a reason nothing in the census would explain.
        assertThat(qualified.predictedEndpointCount()).isEqualTo(3);
    }

    @Test
    @DisplayName("an empty qualification predicts zero, which is what a control corpus must produce")
    void anEmptyQualificationPredictsZero() {
        assertThat(new JaxrsQualification.Qualified(List.of(), List.of(), List.of(), List.of())
                .predictedEndpointCount()).isZero();
    }
}
