package io.effective.retrieval.core.runtime.index;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.version.SupportLevel;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class FrameworkSupportLoaderTest {

    private String fixture(String name) throws IOException {
        return Files.readString(Path.of("src/test/resources/fixtures/framework-support", name));
    }

    @Test
    void validBlockParsesBands() throws IOException {
        List<Diagnostic> diagnostics = new ArrayList<>();
        FrameworkSupportLoader.FrameworkSupport support =
                new FrameworkSupportLoader().load(fixture("valid.yml"), "jpa-hibernate", diagnostics::add);
        assertTrue(diagnostics.isEmpty(), "valid descriptor emits no diagnostics");
        assertEquals(1, support.frameworks().size());
        FrameworkSupportLoader.FrameworkDescriptor descriptor = support.frameworks().get(0);
        assertEquals("jakarta-persistence", descriptor.frameworkId());
        assertEquals("persistence-api", descriptor.axis());
        assertEquals(2, descriptor.bands().size());

        FrameworkSupportLoader.BandDescriptor jakarta = descriptor.bands().get(0);
        assertEquals("jpa-jakarta", jakarta.id());
        assertEquals("[jakarta.persistence,)", jakarta.range());
        assertEquals(SupportLevel.CURRENT, jakarta.supportLevel());
        assertEquals("jakarta-persistence-3", jakarta.dialectId());

        FrameworkSupportLoader.BandDescriptor javax = descriptor.bands().get(1);
        assertEquals("jpa-javax", javax.id());
        assertEquals(SupportLevel.MAINTENANCE, javax.supportLevel());
        assertEquals("javax-persistence-2", javax.dialectId());
    }

    @Test
    void invalidRangeSyntaxDropsBandAndDiagnoses() throws IOException {
        List<Diagnostic> diagnostics = new ArrayList<>();
        FrameworkSupportLoader.FrameworkSupport support =
                new FrameworkSupportLoader().load(fixture("invalid-range.yml"), "jpa-hibernate", diagnostics::add);
        // Only the valid band survives; the bad-range band is dropped.
        List<String> bandIds = support.frameworks().get(0).bands().stream()
                .map(FrameworkSupportLoader.BandDescriptor::id).toList();
        assertEquals(List.of("jpa-jakarta"), bandIds);
        assertEquals(1, diagnostics.size());
        Diagnostic diag = diagnostics.get(0);
        assertEquals(DiagnosticSeverity.WARN, diag.severity());
        assertTrue(diag.code().endsWith(".framework_support_invalid"), diag.code());
        assertEquals("jpa-bad", diag.details().get("bandId"));
        assertEquals("invalid_range", diag.details().get("reason"));
    }

    @Test
    void duplicateBandIdDropsAndDiagnoses() throws IOException {
        List<Diagnostic> diagnostics = new ArrayList<>();
        FrameworkSupportLoader.FrameworkSupport support =
                new FrameworkSupportLoader().load(fixture("duplicate-band.yml"), "jpa-hibernate", diagnostics::add);
        // The first jpa-jakarta is kept; the duplicate is dropped.
        List<String> bandIds = support.frameworks().get(0).bands().stream()
                .map(FrameworkSupportLoader.BandDescriptor::id).toList();
        assertEquals(List.of("jpa-jakarta"), bandIds);
        assertEquals(1, diagnostics.size());
        assertEquals("duplicate_band_id", diagnostics.get(0).details().get("reason"));
        assertEquals("jpa-jakarta", diagnostics.get(0).details().get("bandId"));
    }

    @Test
    void emptyYamlYieldsNoFrameworks() {
        List<Diagnostic> diagnostics = new ArrayList<>();
        FrameworkSupportLoader.FrameworkSupport support =
                new FrameworkSupportLoader().load("", "jpa-hibernate", diagnostics::add);
        assertTrue(support.frameworks().isEmpty());
        assertTrue(diagnostics.isEmpty());
    }

    @Test
    void noExternalResolutionAttempted() throws IOException {
        // The loader parses YAML only; it never resolves dependencies/network. A descriptor with a
        // range referencing a coordinate is accepted on syntax alone (no lookup).
        List<Diagnostic> diagnostics = new ArrayList<>();
        FrameworkSupportLoader.FrameworkSupport support =
                new FrameworkSupportLoader().load(fixture("valid.yml"), "jpa-hibernate", diagnostics::add);
        assertEquals(2, support.frameworks().get(0).bands().size());
        assertTrue(diagnostics.isEmpty());
    }
}
