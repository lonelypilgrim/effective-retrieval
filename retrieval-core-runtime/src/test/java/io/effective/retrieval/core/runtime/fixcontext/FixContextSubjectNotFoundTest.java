package io.effective.retrieval.core.runtime.fixcontext;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import org.junit.jupiter.api.Test;

/**
 * Feature 235 (FR-003b/FR-004/FR-006) — the subject-bearing {@code assemble_fix_context} read model splits
 * the old {@code snapshot == null || empty || unresolved-subject → not_indexed} guard so that a present index
 * with an unresolved subject (loaded-but-empty OR unknown id OR null/blank subject) returns
 * {@code subject_not_found}, while only {@code snapshot == null} stays {@code not_indexed}. The known-subject
 * common case is unchanged. Also pins the corrected hints.
 */
class FixContextSubjectNotFoundTest {

    private final FixContextReadModel model = new FixContextReadModel();
    private static final String SUBJECT = "java.method:com.example.Svc#m()";

    private static GraphSnapshot nonEmpty() {
        return FixContextFixtures.builder()
                .add(SUBJECT, "java.method", "m", "a/Svc.java")
                .build();
    }

    private static GraphSnapshot loadedButEmpty() {
        return new GraphSnapshotStore().build("g", "g", java.util.List.of(), java.util.List.of());
    }

    @Test
    void loadedButEmptyIndexIsSubjectNotFoundNotNotIndexed() {
        FixContextPacket packet = model.assemble(loadedButEmpty(), SUBJECT);
        assertThat(packet.status()).isEqualTo(FixContextPacket.STATUS_SUBJECT_NOT_FOUND);
        assertThat(packet.status()).isNotEqualTo(FixContextPacket.STATUS_NOT_INDEXED);
    }

    @Test
    void unknownSubjectOnNonEmptyIndexIsSubjectNotFoundNotNotIndexed() {
        FixContextPacket packet = model.assemble(nonEmpty(), "java.method:com.example.Absent#nope()");
        assertThat(packet.status()).isEqualTo(FixContextPacket.STATUS_SUBJECT_NOT_FOUND);
    }

    @Test
    void nullOrBlankSubjectOnPresentIndexIsSubjectNotFound() {
        assertThat(model.assemble(nonEmpty(), null).status())
                .isEqualTo(FixContextPacket.STATUS_SUBJECT_NOT_FOUND);
        assertThat(model.assemble(nonEmpty(), "  ").status())
                .isEqualTo(FixContextPacket.STATUS_SUBJECT_NOT_FOUND);
    }

    @Test
    void nullSnapshotIsStillNotIndexed() {
        assertThat(model.assemble(null, SUBJECT).status())
                .isEqualTo(FixContextPacket.STATUS_NOT_INDEXED);
    }

    @Test
    void knownSubjectOnNonEmptyIndexIsUnchangedOk() {
        FixContextPacket packet = model.assemble(nonEmpty(), SUBJECT);
        assertThat(packet.status()).isEqualTo(FixContextPacket.STATUS_OK);
        assertThat(packet.subject().id()).isEqualTo(SUBJECT);
    }

    @Test
    void notIndexedHintNoLongerMentionsTheSubjectAndSubjectNotFoundHintDoesNotSayRunIndex() {
        assertThat(FixContextPacket.NOT_INDEXED_HINT).doesNotContain("subject");
        assertThat(FixContextPacket.NOT_INDEXED_HINT).contains("index");
        assertThat(FixContextPacket.SUBJECT_NOT_FOUND_HINT).doesNotContain("run `index`");
        assertThat(FixContextPacket.SUBJECT_NOT_FOUND_HINT).contains("subject id");
    }
}
