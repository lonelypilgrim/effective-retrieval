package io.effective.retrieval.core.runtime.index;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.dataformat.yaml.YAMLFactory;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.version.SupportLevel;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Feature 122 (FR-013/014, D10): parses the YAML {@code frameworkSupport} block (Jackson YAML,
 * FAIL_ON_UNKNOWN off). Validation checks ONLY two
 * things: invalid version-range syntax and duplicate band ids; it requires NO dependency resolution. A
 * malformed band emits a descriptor-validation diagnostic and is DROPPED; the rest of the descriptor
 * survives. NO Java {@code PluginDescriptor} change.
 */
public class FrameworkSupportLoader {
    private final ObjectMapper mapper = new ObjectMapper(new YAMLFactory())
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    public FrameworkSupport load(String yaml, String pluginId, Consumer<Diagnostic> diagnosticSink) {
        RawFrameworkSupport raw;
        try {
            raw = mapper.readValue(yaml == null || yaml.isBlank() ? "{}" : yaml, RawFrameworkSupport.class);
        } catch (Exception ex) {
            throw new IllegalArgumentException("Invalid frameworkSupport descriptor YAML", ex);
        }
        List<FrameworkDescriptor> frameworks = new ArrayList<>();
        for (RawFramework rawFramework : raw.frameworkSupport()) {
            frameworks.add(validateFramework(rawFramework, pluginId, diagnosticSink));
        }
        return new FrameworkSupport(List.copyOf(frameworks));
    }

    private FrameworkDescriptor validateFramework(RawFramework rawFramework, String pluginId,
            Consumer<Diagnostic> diagnosticSink) {
        List<BandDescriptor> bands = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (RawBand rawBand : rawFramework.bands()) {
            String id = rawBand.id();
            if (id == null || id.isBlank()) {
                continue;
            }
            if (!seen.add(id)) {
                diagnosticSink.accept(invalid(pluginId, id, "duplicate_band_id",
                        "Duplicate frameworkSupport band id '" + id + "' was dropped."));
                continue;
            }
            if (!isValidRange(rawBand.range())) {
                diagnosticSink.accept(invalid(pluginId, id, "invalid_range",
                        "frameworkSupport band '" + id + "' has an invalid version range and was dropped."));
                continue;
            }
            bands.add(new BandDescriptor(id, rawBand.range(), parseSupportLevel(rawBand.supportLevel()),
                    rawBand.dialectId()));
        }
        return new FrameworkDescriptor(rawFramework.frameworkId(), rawFramework.axis(), List.copyOf(bands));
    }

    private static boolean isValidRange(String range) {
        if (range == null || range.isBlank()) {
            return false;
        }
        String trimmed = range.trim();
        // Maven-style bracket range: starts with [ or (, ends with ] or ), and contains a comma.
        boolean openOk = trimmed.startsWith("[") || trimmed.startsWith("(");
        boolean closeOk = trimmed.endsWith("]") || trimmed.endsWith(")");
        return openOk && closeOk && trimmed.indexOf(',') > 0;
    }

    private static SupportLevel parseSupportLevel(String value) {
        if (value == null || value.isBlank()) {
            return SupportLevel.UNKNOWN;
        }
        try {
            return SupportLevel.valueOf(value.trim());
        } catch (IllegalArgumentException ex) {
            return SupportLevel.UNKNOWN;
        }
    }

    private static Diagnostic invalid(String pluginId, String bandId, String reason, String message) {
        return new Diagnostic(pluginId + ".framework_support_invalid", DiagnosticSeverity.WARN, message,
                List.of(), "retrieval-plugin.yml", List.of(),
                "Fix the frameworkSupport band descriptor and re-index.", "framework-support-validation",
                pluginId, Map.of("bandId", bandId, "reason", reason));
    }

    // ---- public descriptor records ----

    public record FrameworkSupport(List<FrameworkDescriptor> frameworks) {
        public FrameworkSupport {
            frameworks = List.copyOf(frameworks == null ? List.of() : frameworks);
        }
    }

    public record FrameworkDescriptor(String frameworkId, String axis, List<BandDescriptor> bands) {
        public FrameworkDescriptor {
            bands = List.copyOf(bands == null ? List.of() : bands);
        }
    }

    public record BandDescriptor(String id, String range, SupportLevel supportLevel, String dialectId) {
    }

    // ---- raw YAML binding records (FAIL_ON_UNKNOWN off) ----

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record RawFrameworkSupport(List<RawFramework> frameworkSupport) {
        private RawFrameworkSupport {
            frameworkSupport = frameworkSupport == null ? List.of() : frameworkSupport;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record RawFramework(String frameworkId, String axis, List<RawBand> bands) {
        private RawFramework {
            bands = bands == null ? List.of() : bands;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record RawBand(String id, String range, String supportLevel, String dialectId) {
    }
}
