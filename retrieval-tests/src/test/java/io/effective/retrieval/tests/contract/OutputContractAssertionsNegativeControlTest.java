package io.effective.retrieval.tests.contract;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/**
 * Feature 130 (US3 / T034): the negative control that proves the contract suite has teeth. Each case
 * introduces ONE non-conforming property into an otherwise-valid compact ArtifactRef and asserts
 * {@link OutputContractAssertions} FAILS; the conforming baseline asserts it PASSES. Without this, a
 * vacuous or always-passing assertion would silently let format drift through.
 */
class OutputContractAssertionsNegativeControlTest {

    private static final Set<String> REGISTERED = Set.of("java.method", "spring.bean");

    private static Map<String, Object> conformingRef() {
        Map<String, Object> location = new LinkedHashMap<>();
        location.put("path", "src/main/java/com/acme/OrderService.java");
        location.put("startLine", 10);
        location.put("endLine", 14);
        location.put("rangePrecision", "ARTIFACT_RANGE");
        location.put("coordinateSource", "PRIMARY_EVIDENCE");
        Map<String, Object> ref = new LinkedHashMap<>();
        ref.put("id", "java.method:com.acme.OrderService#all()");
        ref.put("name", "all");
        ref.put("location", location);
        ref.put("confidence", "EXACT");
        return ref;
    }

    @Test
    void conformingRefPasses() {
        assertThatCode(() -> OutputContractAssertions.assertRefMapContract(conformingRef(), REGISTERED, "baseline"))
                .doesNotThrowAnyException();
    }

    @Test
    void unregisteredKindPrefixFails() {
        Map<String, Object> ref = conformingRef();
        ref.put("id", "made.up.kind:com.acme.X");
        assertThatThrownBy(() -> OutputContractAssertions.assertRefMapContract(ref, REGISTERED, "neg"))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("registered kind");
    }

    @Test
    void idWithoutKindPrefixFails() {
        Map<String, Object> ref = conformingRef();
        ref.put("id", "no-colon-here");
        assertThatThrownBy(() -> OutputContractAssertions.assertRefMapContract(ref, REGISTERED, "neg"))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("kind:");
    }

    @Test
    void duplicatedArtifactIdFails() {
        Map<String, Object> ref = conformingRef();
        ref.put("artifactId", ref.get("id"));
        assertThatThrownBy(() -> OutputContractAssertions.assertRefMapContract(ref, REGISTERED, "neg"))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("artifactId");
    }

    @Test
    void sourceLocationStringFails() {
        Map<String, Object> ref = conformingRef();
        ref.put("sourceLocation", "src/main/java/com/acme/OrderService.java");
        assertThatThrownBy(() -> OutputContractAssertions.assertRefMapContract(ref, REGISTERED, "neg"))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("sourceLocation");
    }

    @Test
    void nullFieldFails() {
        Map<String, Object> ref = conformingRef();
        ref.put("qualifiedName", null);
        assertThatThrownBy(() -> OutputContractAssertions.assertRefMapContract(ref, REGISTERED, "neg"))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("must not be null");
    }

    @Test
    void emptyCollectionFieldFails() {
        Map<String, Object> ref = conformingRef();
        ref.put("tags", List.of());
        assertThatThrownBy(() -> OutputContractAssertions.assertRefMapContract(ref, REGISTERED, "neg"))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("must not be empty");
    }

    @Test
    void missingNameFails() {
        Map<String, Object> ref = conformingRef();
        ref.remove("name");
        assertThatThrownBy(() -> OutputContractAssertions.assertRefMapContract(ref, REGISTERED, "neg"))
                .isInstanceOf(AssertionError.class)
                .hasMessageContaining("name");
    }

    @Test
    void revertingTheDefectMakesItPassAgain() {
        // The defect→fail→revert→pass cycle the spec's independent test requires.
        Map<String, Object> broken = conformingRef();
        broken.put("artifactId", broken.get("id"));
        assertThat(broken).containsKey("artifactId");
        broken.remove("artifactId");
        assertThatCode(() -> OutputContractAssertions.assertRefMapContract(broken, REGISTERED, "reverted"))
                .doesNotThrowAnyException();
    }
}
