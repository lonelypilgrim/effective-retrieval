package io.effective.retrieval.core.api.model.review;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.effective.retrieval.core.api.model.review.ArchitectureSection.HubFact;
import io.effective.retrieval.core.api.model.review.ArchitectureSection.InstabilityFact;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** Feature 214 (RC2a): contract tests for the {@link ArchitectureSection} record family. */
class ArchitectureSectionModelTest {

    @Test
    void accessorsRoundTrip() {
        InstabilityFact inst = new InstabilityFact(0.75, 3, 1);
        HubFact hub = new HubFact(2, 5, true);
        ArchitectureSection s = new ArchitectureSection("modA", inst, true, List.of("modA", "modB", "modA"),
                false, hub, "role.service");
        assertThat(s.module()).isEqualTo("modA");
        assertThat(s.instability()).isEqualTo(inst);
        assertThat(s.instability().value()).isEqualTo(0.75);
        assertThat(s.instability().ce()).isEqualTo(3);
        assertThat(s.instability().ca()).isEqualTo(1);
        assertThat(s.cyclic()).isTrue();
        assertThat(s.cyclePath()).containsExactly("modA", "modB", "modA");
        assertThat(s.cyclePathTruncated()).isFalse();
        assertThat(s.hub()).isEqualTo(hub);
        assertThat(s.hub().afferent()).isEqualTo(2);
        assertThat(s.hub().efferent()).isEqualTo(5);
        assertThat(s.hub().isHub()).isTrue();
        assertThat(s.role()).isEqualTo("role.service");
    }

    @Test
    void nullModuleAndRoleCoerceToEmptyAndNullPathToEmptyList() {
        ArchitectureSection s = new ArchitectureSection(null, null, false, null, false,
                new HubFact(0, 0, false), null);
        assertThat(s.module()).isEmpty();
        assertThat(s.role()).isEmpty();
        assertThat(s.cyclePath()).isEmpty();
        assertThat(s.instability()).isNull();
    }

    @Test
    void cyclePathIsDefensivelyCopiedAndUnmodifiable() {
        List<String> input = new ArrayList<>(List.of("modA", "modB"));
        ArchitectureSection s = new ArchitectureSection("modA", null, true, input, false,
                new HubFact(0, 0, false), "");
        input.add("modC"); // mutate the source after construction
        assertThat(s.cyclePath()).containsExactly("modA", "modB"); // record unaffected
        assertThatThrownBy(() -> s.cyclePath().add("modD"))
                .isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void targetReviewSixArgConstructorDefaultsArchitectureToNull() {
        // The back-compat 6-arg TargetReview ctor (code-reviewer / test-reviewer) leaves architecture null;
        // the 7-arg ctor carries it.
        TargetReview six = new TargetReview("java.class:io.Foo", null, null, null, null, null);
        assertThat(six.architecture()).isNull();
        ArchitectureSection a = new ArchitectureSection("m", null, false, List.of(), false,
                new HubFact(0, 0, false), "");
        TargetReview seven = new TargetReview("java.class:io.Foo", null, null, null, null, null, a);
        assertThat(seven.architecture()).isSameAs(a);
    }

    @Test
    void instabilityNullDistinctFromZeroValue() {
        ArchitectureSection withZero = new ArchitectureSection("m", new InstabilityFact(0.0, 0, 4), false,
                List.of(), false, new HubFact(0, 4, false), "");
        // I=0.0 (fully stable: only afferent deps) is a REAL value, distinct from null (not derivable).
        assertThat(withZero.instability()).isNotNull();
        assertThat(withZero.instability().value()).isEqualTo(0.0);
        assertThat(withZero.instability().ce()).isEqualTo(0);
    }
}
