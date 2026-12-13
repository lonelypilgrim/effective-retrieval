package io.effective.retrieval.core.runtime.index;

import java.lang.reflect.Constructor;
import java.lang.reflect.Modifier;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * T004: verifies every SnapshotDiagnosticCodes constant has the exact stable string value
 * and that the class is non-instantiable.
 */
class SnapshotDiagnosticCodesTest {

    @Test
    void snapshotImportedCode() {
        assertThat(SnapshotDiagnosticCodes.IMPORTED).isEqualTo("snapshot.imported");
    }

    @Test
    void integrityFailedCode() {
        assertThat(SnapshotDiagnosticCodes.INTEGRITY_FAILED).isEqualTo("snapshot.integrity_failed");
    }

    @Test
    void versionUnsupportedCode() {
        assertThat(SnapshotDiagnosticCodes.VERSION_UNSUPPORTED).isEqualTo("snapshot.version_unsupported");
    }

    @Test
    void bundleIncompleteCode() {
        assertThat(SnapshotDiagnosticCodes.BUNDLE_INCOMPLETE).isEqualTo("snapshot.bundle_incomplete");
    }

    @Test
    void generationIncoherentCode() {
        assertThat(SnapshotDiagnosticCodes.GENERATION_INCOHERENT).isEqualTo("snapshot.generation_incoherent");
    }

    @Test
    void profileChangedCode() {
        assertThat(SnapshotDiagnosticCodes.PROFILE_CHANGED).isEqualTo("snapshot.profile_changed");
    }

    @Test
    void noBundleFoundCode() {
        assertThat(SnapshotDiagnosticCodes.NO_BUNDLE_FOUND).isEqualTo("snapshot.no_bundle_found");
    }

    @Test
    void unsafeEntryCode() {
        assertThat(SnapshotDiagnosticCodes.UNSAFE_ENTRY).isEqualTo("snapshot.unsafe_entry");
    }

    @Test
    void indexExistsCode() {
        assertThat(SnapshotDiagnosticCodes.INDEX_EXISTS).isEqualTo("snapshot.index_exists");
    }

    @Test
    void importErrorCode() {
        assertThat(SnapshotDiagnosticCodes.IMPORT_ERROR).isEqualTo("snapshot.import_error");
    }

    @Test
    void exportErrorCode() {
        assertThat(SnapshotDiagnosticCodes.EXPORT_ERROR).isEqualTo("snapshot.export_error");
    }

    @Test
    void classIsNonInstantiable() throws Exception {
        // All constructors must be private
        for (Constructor<?> ctor : SnapshotDiagnosticCodes.class.getDeclaredConstructors()) {
            assertThat(Modifier.isPrivate(ctor.getModifiers()))
                    .as("constructor must be private")
                    .isTrue();
            ctor.setAccessible(true);
            assertThatThrownBy(ctor::newInstance);
        }
    }

    @Test
    void classIsFinal() {
        assertThat(Modifier.isFinal(SnapshotDiagnosticCodes.class.getModifiers()))
                .as("class must be final")
                .isTrue();
    }
}
