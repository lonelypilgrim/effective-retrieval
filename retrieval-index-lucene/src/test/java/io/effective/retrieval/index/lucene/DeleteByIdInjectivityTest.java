package io.effective.retrieval.index.lucene;

import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

import io.effective.retrieval.core.api.model.Artifact;

import static io.effective.retrieval.index.lucene.LuceneArtifactSearchFixtures.artifact;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 157 (T012/T-3, FR-018, D6/RISK-2): {@code deleteById} keys on the case-EXACT {@code ID}
 * term, NOT {@code ID_NORMALIZED} (which is non-injective: {@code trim().toLowerCase}). Evicting id
 * A must remove EXACTLY A and leave a case-variant sibling AND a name/prefix-sharing sibling intact.
 */
class DeleteByIdInjectivityTest {

    private Artifact a(String id, String name) {
        return artifact(id, "java.class", "root", name, "com.acme." + name,
                name + " searchable", "src/main/java/com/acme/" + name + ".java:L1-L2");
    }

    @Test
    void deleteByIdRemovesExactlyTheTargetLeavingCaseVariantAndPrefixSiblingIntact() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        // A and its case-variant differ ONLY in case → they collide under normalize() but are distinct
        // ids. A prefix-sharing sibling shares the leading characters of A's id.
        Artifact target = a("java.class:com.acme.Patient", "Patient");
        Artifact caseVariant = a("java.class:com.acme.patient", "patientLower");
        Artifact prefixSibling = a("java.class:com.acme.PatientService", "PatientService");
        search.index(List.of(target, caseVariant, prefixSibling));

        assertThat(search.documentCount()).isEqualTo(3);
        search.deleteById("java.class:com.acme.Patient");

        // Exactly ONE document was removed (3 → 2). An ID_NORMALIZED-keyed delete would have removed
        // BOTH case-variants (collapsing to 1), over-deleting the sibling.
        assertThat(search.documentCount()).isEqualTo(2);
        // The case-variant sibling survives — getById is case-INSENSITIVE (keys on ID_NORMALIZED), so a
        // lookup of either case now resolves to the surviving lowercase doc.
        Optional<Artifact> survivor = search.getById("java.class:com.acme.patient");
        assertThat(survivor).isPresent();
        assertThat(survivor.get().id()).isEqualTo("java.class:com.acme.patient");
        // The prefix-sharing sibling survives.
        assertThat(search.getById("java.class:com.acme.PatientService")).isPresent();
    }

    @Test
    void fullRebuildUpdateKeysOnCaseExactIdSoCaseVariantIdsCoexist() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        // Two ids differing only in case must BOTH survive the full-rebuild index path (previously they
        // clobbered each other because updateDocument keyed on ID_NORMALIZED — the latent collision D6).
        search.index(List.of(
                a("java.class:com.acme.Patient", "Patient"),
                a("java.class:com.acme.patient", "patientLower")));

        // Both case-variant docs coexist (count 2). An ID_NORMALIZED-keyed updateDocument would have
        // clobbered one with the other, leaving a single doc (the latent collision D6 fixes).
        assertThat(search.documentCount()).isEqualTo(2);
    }

    @Test
    void deleteByIdIsNoOpForBlankOrUnknownId() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(a("java.class:com.acme.Foo", "Foo")));
        search.deleteById("");
        search.deleteById("java.class:com.acme.DoesNotExist");
        assertThat(search.getById("java.class:com.acme.Foo")).isPresent();
    }
}
