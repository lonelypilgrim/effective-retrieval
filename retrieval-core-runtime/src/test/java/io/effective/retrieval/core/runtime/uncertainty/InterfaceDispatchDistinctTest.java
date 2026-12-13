package io.effective.retrieval.core.runtime.uncertainty;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 167 (T017, US1, I-1) — {@code interfaceDispatchCount} derives from the structural
 * {@code declaringTypeIsInterface} (a {@code declares} edge from a {@code java.interface}), NOT from
 * {@code candidateCount}. A declaring-class-fallback callee does NOT increment it; an interface-declared
 * callee does.
 */
class InterfaceDispatchDistinctTest {

    private static final UncertaintyReadModel MODEL = new UncertaintyReadModel();
    private static final String S = "java.method:S";

    @Test
    void fallbackDoesNotIncrementButInterfaceDeclaredCalleeDoes() {
        GraphSnapshot snapshot = UncertaintyFixtures.builder()
                .add(S, "java.method", "S")
                .add("java.class:Base", "java.class", "Base")
                .add("java.method:fallbackMember", "java.method", "fallbackMember")
                .add("java.interface:Repo", "java.interface", "Repo")
                .add("java.method:ifaceMember", "java.method", "ifaceMember")
                // a fallback callee whose declaring type is a CLASS → does NOT count toward interfaceDispatch.
                .fallbackCall(S, "java.method:fallbackMember", Confidence.HEURISTIC, 3)
                .declares("java.class:Base", "java.method:fallbackMember")
                // a callee whose declaring type IS an interface → counts toward interfaceDispatch.
                .calls(S, "java.method:ifaceMember", Confidence.EXACT)
                .declares("java.interface:Repo", "java.method:ifaceMember")
                .build();

        UncertaintyBlock block = MODEL.compose(snapshot, snapshot.artifact(S).orElseThrow());

        assertThat(block.interfaceDispatchCount()).isEqualTo(1);
        // candidateCount=3 fallback present but did NOT bump interfaceDispatch (distinct signals).
        assertThat(block.unpinnedCalls()).hasSize(1);
        assertThat(block.clean()).isFalse();
    }

    @Test
    void noInterfaceDeclaredCalleesYieldsZero() {
        GraphSnapshot snapshot = UncertaintyFixtures.builder()
                .add(S, "java.method", "S")
                .add("java.class:Base", "java.class", "Base")
                .add("java.method:m", "java.method", "m")
                .calls(S, "java.method:m", Confidence.EXACT)
                .declares("java.class:Base", "java.method:m")
                .build();
        UncertaintyBlock block = MODEL.compose(snapshot, snapshot.artifact(S).orElseThrow());
        assertThat(block.interfaceDispatchCount()).isZero();
        assertThat(block.clean()).isTrue();
    }
}
