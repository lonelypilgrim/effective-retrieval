package io.effective.retrieval.plugin.scheduling;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * T007 (FND, research D3) — the OWN in-memory {@code (FQCN,name)→java.method} index, mirroring
 * {@code SpringBeanIndex.methodsFor}/{@code typeByQualifiedName}: id-sorted method lookups, overload sets,
 * the unique {@code java.class} type lookup, and exact-empty negatives.
 */
class SchedulingMethodIndexTest {

    private static final List<Evidence> EV =
            List.of(new Evidence("java-source", "src/X.java", 1, 1, "", "x", Confidence.EXACT));

    private static Artifact javaMethod(String fqcnSig) {
        return new Artifact("java.method:" + fqcnSig, "java.method", "root", fqcnSig, fqcnSig,
                fqcnSig, fqcnSig, "src/X.java", Map.of(), "java-source", "gen-1", EV);
    }

    private static Artifact javaClass(String fqcn) {
        return new Artifact("java.class:" + fqcn, "java.class", "root", fqcn, fqcn,
                fqcn, fqcn, "src/X.java", Map.of(), "java-source", "gen-1", EV);
    }

    @Test
    void methodsForReturnsTheMatchingMethodSortedById() {
        SchedulingMethodIndex index = SchedulingMethodIndex.from(List.of(
                javaMethod("com.acme.Jobs#nightly()"),
                javaMethod("com.acme.Jobs#other()"),
                javaClass("com.acme.Jobs")));

        assertThat(index.methodsFor("com.acme.Jobs", "nightly"))
                .extracting(Artifact::id)
                .containsExactly("java.method:com.acme.Jobs#nightly()");
    }

    @Test
    void methodsForReturnsBothOverloadsInIdOrder() {
        SchedulingMethodIndex index = SchedulingMethodIndex.from(List.of(
                javaMethod("com.acme.Jobs#run(String)"),
                javaMethod("com.acme.Jobs#run(int)")));

        assertThat(index.methodsFor("com.acme.Jobs", "run"))
                .extracting(Artifact::id)
                .containsExactly(
                        "java.method:com.acme.Jobs#run(String)",
                        "java.method:com.acme.Jobs#run(int)");
    }

    @Test
    void methodsForUnknownTypeOrNameIsEmpty() {
        SchedulingMethodIndex index = SchedulingMethodIndex.from(List.of(
                javaMethod("com.acme.Jobs#nightly()")));

        assertThat(index.methodsFor("com.acme.Other", "nightly")).isEmpty();
        assertThat(index.methodsFor("com.acme.Jobs", "missing")).isEmpty();
    }

    @Test
    void typeByQualifiedNameReturnsTheUniqueIndexedType() {
        SchedulingMethodIndex index = SchedulingMethodIndex.from(List.of(
                javaClass("com.acme.Jobs"),
                javaMethod("com.acme.Jobs#nightly()")));

        assertThat(index.typeByQualifiedName("com.acme.Jobs"))
                .map(Artifact::id)
                .hasValue("java.class:com.acme.Jobs");
    }

    @Test
    void typeByQualifiedNameIsEmptyWhenAbsent() {
        SchedulingMethodIndex index = SchedulingMethodIndex.from(List.of(
                javaMethod("com.acme.Jobs#nightly()")));

        assertThat(index.typeByQualifiedName("com.acme.Jobs")).isEmpty();
        assertThat(index.typeByQualifiedName("com.acme.Missing")).isEmpty();
    }
}
