package io.effective.retrieval.mcp.tools;

import io.effective.retrieval.core.runtime.index.ManifestStatusReader;
import io.effective.retrieval.core.runtime.quality.FeatureLocCounter;
import io.effective.retrieval.core.runtime.quality.LinkResolutionReadModel;
import io.effective.retrieval.core.runtime.quality.LinkResolutionReadModel.LinkResolution;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public record QualityReportTool(String name, int maxResponseSize) {
    private static final double MINIMUM_RATIO = 2.0d;
    private static final ManifestStatusReader MANIFEST_READER = new ManifestStatusReader();
    private static final LinkResolutionReadModel LINK_RESOLUTION = new LinkResolutionReadModel();

    public QualityReportTool() {
        this("quality_report", 32768);
    }

    public Map<String, Object> report(Path projectRoot, String baseRef) {
        if (projectRoot == null || !Files.isDirectory(projectRoot)) {
            throw new IllegalArgumentException("Missing or invalid project_root");
        }
        Path normalizedRoot = projectRoot.toAbsolutePath().normalize();
        FeatureLocCounter.LocReport locReport = new FeatureLocCounter().count(normalizedRoot);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("projectRoot", normalizedRoot.toString());
        payload.put("baseRef", baseRef == null || baseRef.isBlank() ? "working-tree" : baseRef);
        payload.put("productionJavaLoc", locReport.productionJavaLoc());
        payload.put("executableTestLoc", locReport.executableTestLoc());
        payload.put("testToProductionRatio", ratio(locReport.ratio()));
        payload.put("minimumRatio", ratio(MINIMUM_RATIO));
        payload.put("passed", locReport.passes(MINIMUM_RATIO));
        payload.put("testLocGap", locReport.testLocGap(MINIMUM_RATIO));
        // INFORMATIONAL per-module breakdown; never alters the authoritative project-wide verdict above.
        List<Map<String, Object>> modules = new ArrayList<>();
        for (FeatureLocCounter.ModuleLocCount m : locReport.modules()) {
            Map<String, Object> entry = new LinkedHashMap<>();
            entry.put("module", m.module());
            entry.put("productionJavaLoc", m.productionJavaLoc());
            entry.put("executableTestLoc", m.executableTestLoc());
            entry.put("ratio", ratio(m.ratio()));
            entry.put("meetsMinimum", m.meetsMinimum(MINIMUM_RATIO));
            modules.add(entry);
        }
        payload.put("modules", modules);
        // Feature 264: INFORMATIONAL link-resolution observability block — a pure aggregate over the
        // persisted manifest's validation summary, gated so an absent/corrupt manifest still returns the LOC
        // verdict above unchanged and never throws. Never alters `passed`.
        payload.put("linkResolution", linkResolutionBlock(normalizedRoot));
        return payload;
    }

    private static Map<String, Object> linkResolutionBlock(Path projectRoot) {
        ManifestStatusReader.ManifestSummarySource source =
                MANIFEST_READER.validationSummaryForRoot(projectRoot);
        LinkResolution resolution = switch (source.kind()) {
            case ABSENT -> LinkResolutionReadModel.notIndexed();
            case CORRUPT -> LinkResolutionReadModel.corrupt();
            case PUBLICATION_INCOMPLETE -> LinkResolutionReadModel.incompletePublication();
            case PRESENT -> LINK_RESOLUTION.fromSummary(source.summary(), source.lacksPersistedSummary());
        };
        return serialize(resolution);
    }

    /** Schema-ordered serialization; JSON nulls are preserved (present-but-null, FR-001/FR-005/FR-006). */
    private static Map<String, Object> serialize(LinkResolution resolution) {
        Map<String, Object> block = new LinkedHashMap<>();
        block.put("available", resolution.available());
        block.put("unavailableReason", resolution.unavailableReason());
        block.put("generationId", resolution.generationId());
        block.put("generatedLinkCount", resolution.generatedLinkCount());
        block.put("graphLinkCount", resolution.graphLinkCount());
        block.put("droppedLinkCount", resolution.droppedLinkCount());
        block.put("resolutionRate", resolution.resolutionRate());
        block.put("droppedReason", resolution.droppedReason());
        block.put("reasonCounts", new LinkedHashMap<>(resolution.reasonCounts()));
        block.put("byLinkType", new LinkedHashMap<>(resolution.byLinkType()));
        return block;
    }

    private static String ratio(double value) {
        if (Double.isInfinite(value)) {
            return "Infinity";
        }
        return String.format(Locale.ROOT, "%.3f", value);
    }
}
