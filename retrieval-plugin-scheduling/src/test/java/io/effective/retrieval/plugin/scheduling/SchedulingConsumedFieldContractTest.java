package io.effective.retrieval.plugin.scheduling;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T053 (TQ-005, RC-005 — mirrors {@code SpringDataConsumedFieldContractTest}) — the cross-plugin
 * consumed-field contract guard for {@link SchedulingMethodIndex}.
 *
 * <p>The scheduling plugin has NO runtime dependency on {@code retrieval-plugin-java-source}; it resolves
 * {@code scheduling.runs} targets purely from the generic {@code java.method} / {@code java.class} graph data
 * already present in the artifact snapshot. The ONLY shape it consumes is:
 *
 * <ul>
 *   <li>the {@code kind} string {@code "java.method"} (and {@code "java.class"}/{@code "java.interface"}/
 *       {@code "java.record"}/{@code "java.enum"} for the INFERRED class fallback);</li>
 *   <li>the {@code qualifiedName} format {@code <FQCN>#<methodName>(<paramType>,...)} — i.e. the FQCN, a
 *       literal {@code '#'} separator, the method name, then a {@code '('} opening the parameter list.
 *       {@code methodsFor(FQCN, name)} matches on the prefix {@code FQCN + "#" + name + "("}.</li>
 * </ul>
 *
 * <p>This is a GREEN-from-substrate characterization test (it passes with the index as shipped): if a future
 * java-source change RENAMES the {@code java.method} kind, or changes the {@code qualifiedName} format (e.g.
 * drops the {@code '#'} separator, or moves the param list to a separate field), these assertions break
 * LOUDLY here instead of the scheduling plugin silently mis-resolving (or dropping) every {@code runs} link.
 */
class SchedulingConsumedFieldContractTest {

    private static final List<Evidence> EV =
            List.of(new Evidence("java-source", "src/main/java/com/acme/Jobs.java", 1, 1, "", "x", Confidence.EXACT));

    /** A synthetic {@code java.method} in the EXACT shape the index consumes: kind + {@code <FQCN>#<sig>}. */
    private static Artifact javaMethod(String qualifiedNameWithSig) {
        return new Artifact("java.method:" + qualifiedNameWithSig, "java.method", "root",
                qualifiedNameWithSig, qualifiedNameWithSig, qualifiedNameWithSig, qualifiedNameWithSig,
                "src/main/java/com/acme/Jobs.java", Map.of(), "java-source", "gen-1", EV);
    }

    /** A synthetic artifact with an arbitrary kind/qualifiedName, to model a java-source rename. */
    private static Artifact artifact(String kind, String qualifiedName) {
        return new Artifact(kind + ":" + qualifiedName, kind, "root", qualifiedName, qualifiedName,
                qualifiedName, qualifiedName, "src/main/java/com/acme/Jobs.java", Map.of(),
                "java-source", "gen-1", EV);
    }

    @Test
    void indexResolvesTheGenericJavaMethodQualifiedNameShape() {
        // The contract shape: kind "java.method", qualifiedName "<FQCN>#<name>(<params>)".
        SchedulingMethodIndex index = SchedulingMethodIndex.from(List.of(
                javaMethod("com.acme.Jobs#nightly()")));

        assertThat(index.methodsFor("com.acme.Jobs", "nightly"))
                .extracting(Artifact::id)
                .containsExactly("java.method:com.acme.Jobs#nightly()");
    }

    @Test
    void aRenamedJavaMethodKindIsNotResolved() {
        // If java-source ever renamed the method kind (e.g. "java.function"), the index must NOT resolve it —
        // methodsFor filters strictly on kind == "java.method". This guards the consumed kind string.
        SchedulingMethodIndex index = SchedulingMethodIndex.from(List.of(
                artifact("java.function", "com.acme.Jobs#nightly()")));

        assertThat(index.methodsFor("com.acme.Jobs", "nightly")).isEmpty();
    }

    @Test
    void aRenamedQualifiedNameFormatWithoutTheHashSignatureIsNotResolved() {
        // If java-source dropped the "#" separator (e.g. "com.acme.Jobs.nightly()" or "com.acme.Jobs::nightly"),
        // the FQCN+"#"+name+"(" prefix match fails and the method is NOT resolved — the rename breaks loudly.
        SchedulingMethodIndex dotSeparated = SchedulingMethodIndex.from(List.of(
                javaMethod("com.acme.Jobs.nightly()")));
        assertThat(dotSeparated.methodsFor("com.acme.Jobs", "nightly")).isEmpty();

        SchedulingMethodIndex doubleColon = SchedulingMethodIndex.from(List.of(
                javaMethod("com.acme.Jobs::nightly()")));
        assertThat(doubleColon.methodsFor("com.acme.Jobs", "nightly")).isEmpty();
    }

    @Test
    void aQualifiedNameWithoutTheParenParameterListIsNotResolved() {
        // The prefix the index matches REQUIRES the "(" that opens the parameter list. A bare "<FQCN>#<name>"
        // with no paren (a hypothetical field-format change) does NOT match — guarding the signature shape.
        SchedulingMethodIndex index = SchedulingMethodIndex.from(List.of(
                javaMethod("com.acme.Jobs#nightly")));

        assertThat(index.methodsFor("com.acme.Jobs", "nightly")).isEmpty();
    }

    @Test
    void theInferredClassFallbackConsumesTheJavaTypeKindsByExactFqcn() {
        // The INFERRED java.class fallback consumes the java type kinds keyed by the EXACT FQCN qualifiedName
        // (no "#"). A renamed type kind is NOT resolved as a fallback target.
        SchedulingMethodIndex index = SchedulingMethodIndex.from(List.of(
                artifact("java.class", "com.acme.Jobs")));
        assertThat(index.typeByQualifiedName("com.acme.Jobs"))
                .map(Artifact::id).hasValue("java.class:com.acme.Jobs");

        SchedulingMethodIndex renamed = SchedulingMethodIndex.from(List.of(
                artifact("java.type", "com.acme.Jobs")));
        assertThat(renamed.typeByQualifiedName("com.acme.Jobs")).isEmpty();
    }
}
