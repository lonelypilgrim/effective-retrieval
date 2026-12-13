package io.effective.retrieval.core.runtime.profile;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.ManualLinkSpec;
import io.effective.retrieval.core.api.model.ProfileDiagnosticCodes;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProjectProfileLoaderManualLinksTest {

    @TempDir
    Path tempDir;

    private final ProjectProfileLoader loader = new ProjectProfileLoader();

    private ProjectProfileLoader.LoadedProfile load(String yaml, List<Diagnostic> sink) throws Exception {
        Files.writeString(tempDir.resolve("retrieval-profile.yml"), yaml);
        return loader.loadProfile(tempDir, sink);
    }

    @Test
    void validManualLinksListParsesIntoTrimmedSpecs() throws Exception {
        List<Diagnostic> sink = new ArrayList<>();
        ProjectProfileLoader.LoadedProfile loaded = load("""
                manualLinks:
                  - from: "  global_property:timeout  "
                    to: "spring.bean:dataSource"
                    type: "configures"
                    rationale: "  pool timeout read on startup  "
                """, sink);

        assertThat(loaded.manualLinks()).containsExactly(new ManualLinkSpec(
                "global_property:timeout", "spring.bean:dataSource", "configures",
                "pool timeout read on startup"));
        assertThat(sink).noneMatch(d -> ProfileDiagnosticCodes.SETTINGS_MALFORMED.equals(d.code()));
    }

    @Test
    void absentKeyYieldsEmptyListAndZeroDiagnostics() throws Exception {
        List<Diagnostic> sink = new ArrayList<>();
        ProjectProfileLoader.LoadedProfile loaded = load("include:\n  - \"src/**\"\n", sink);

        assertThat(loaded.manualLinks()).isEmpty();
        assertThat(sink).noneMatch(d -> d.code().startsWith("manual_link"));
        assertThat(sink).noneMatch(d -> ProfileDiagnosticCodes.SETTINGS_MALFORMED.equals(d.code()));
    }

    @Test
    void emptyListYieldsEmptyList() throws Exception {
        List<Diagnostic> sink = new ArrayList<>();
        ProjectProfileLoader.LoadedProfile loaded = load("manualLinks: []\n", sink);

        assertThat(loaded.manualLinks()).isEmpty();
        assertThat(sink).noneMatch(d -> ProfileDiagnosticCodes.SETTINGS_MALFORMED.equals(d.code()));
    }

    @Test
    void nonListValueEmitsMalformedWarnAndEmptyList() throws Exception {
        List<Diagnostic> sink = new ArrayList<>();
        ProjectProfileLoader.LoadedProfile loaded = load("manualLinks: just-a-scalar\n", sink);

        assertThat(loaded.manualLinks()).isEmpty();
        assertThat(sink)
                .filteredOn(d -> ProfileDiagnosticCodes.SETTINGS_MALFORMED.equals(d.code()))
                .singleElement()
                .satisfies(d -> assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN));
    }

    @Test
    void nonMapItemIsSkippedWithMalformedWarnAndValidItemsRetained() throws Exception {
        List<Diagnostic> sink = new ArrayList<>();
        ProjectProfileLoader.LoadedProfile loaded = load("""
                manualLinks:
                  - "not-a-mapping"
                  - from: "a"
                    to: "b"
                    type: "configures"
                    rationale: "why"
                """, sink);

        assertThat(loaded.manualLinks())
                .containsExactly(new ManualLinkSpec("a", "b", "configures", "why"));
        assertThat(sink)
                .filteredOn(d -> ProfileDiagnosticCodes.SETTINGS_MALFORMED.equals(d.code()))
                .singleElement()
                .satisfies(d -> assertThat(d.severity()).isEqualTo(DiagnosticSeverity.WARN));
    }

    @Test
    void mapWithMissingKeysBecomesSpecWithEmptyStringsAndNeverThrows() throws Exception {
        List<Diagnostic> sink = new ArrayList<>();
        ProjectProfileLoader.LoadedProfile loaded = load("""
                manualLinks:
                  - from: "a"
                """, sink);

        // Missing to/type/rationale → "" (null → "" in ManualLinkSpec); loading does not throw and
        // emits no malformed WARN (the empty fields are the emitter's concern, not the loader's).
        assertThat(loaded.manualLinks())
                .containsExactly(new ManualLinkSpec("a", "", "", ""));
        assertThat(sink).noneMatch(d -> ProfileDiagnosticCodes.SETTINGS_MALFORMED.equals(d.code()));
    }
}
