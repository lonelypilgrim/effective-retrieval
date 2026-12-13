package io.effective.retrieval.core.api.output;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.CoordinateSource;
import io.effective.retrieval.core.api.model.ModuleSource;
import io.effective.retrieval.core.api.model.RangePrecision;
import io.effective.retrieval.core.api.model.RankedResult;
import io.effective.retrieval.core.api.model.SourceLocation;
import io.effective.retrieval.core.api.model.SourceLocationDeriver;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Feature 130 — the single producer of the compact <b>ArtifactRef</b> shape used by every
 * tool/command (search, trace, impact, flow, structure, fix-context). Realized as a canonical
 * {@link LinkedHashMap} (the pipeline currency — {@code core-api} carries no JSON dependency and
 * tools build maps), so plugins and tools never hand-build a divergent reference (FR-008, FR-011).
 *
 * <p>Compaction rules applied here (the serializer adds Rule 1 null/empty omission + Rule 3 hoist):
 * <ul>
 *   <li><b>Rule 2</b>: never emits {@code artifactId} (==id) or a {@code sourceLocation} string
 *       (==location.path).</li>
 *   <li><b>Rule 2a</b>: omits {@code qualifiedName} only when it equals {@code id} after the first
 *       {@code ':'} (and when blank); retained otherwise (spring.bean/db.table/liquibase).</li>
 *   <li>Omits {@code module}/{@code moduleSource} when {@link ModuleSource#DEFAULTED} (the {@code root}
 *       sentinel), so a default never looks discovered.</li>
 *   <li>Emits a structured {@code location} object; {@code coordinateSource} is hoistable.</li>
 * </ul>
 */
public final class ArtifactRefFactory {

    private ArtifactRefFactory() {
    }

    /** Build the compact identity reference for a search/graph result. */
    public static Map<String, Object> compactRef(RankedResult r) {
        return compactRef(r.id(), r.name(), r.qualifiedName(), r.kind(),
                r.module(), r.moduleSource(), r.location(), r.confidence());
    }

    /**
     * Feature 130 (US2): the general compact-{@code ArtifactRef} builder from individual identity
     * fields, so every composite tool (impact/trace/flow/structure/fix-context) emits the SAME shape
     * as search. Applies Rule 2 (no artifactId/sourceLocation string), Rule 2a (qualifiedName omitted
     * when {@code == id} suffix), DEFAULTED-module omission, and the structured {@code location}.
     */
    public static Map<String, Object> compactRef(
            String id, String name, String qualifiedName, String kind,
            String module, ModuleSource moduleSource, SourceLocation location, Confidence confidence) {
        Map<String, Object> ref = new LinkedHashMap<>();
        ref.put("id", id);
        ref.put("name", name);
        if (qualifiedName != null && !qualifiedName.isBlank()
                && id != null && !qualifiedName.equals(idSuffix(id))) {
            ref.put("qualifiedName", qualifiedName);
        }
        if (kind != null) {
            ref.put("kind", kind);
        }
        if (module != null && moduleSource != ModuleSource.DEFAULTED) {
            ref.put("module", module);
            if (moduleSource != null) {
                ref.put("moduleSource", moduleSource.name());
            }
        }
        ref.put("location", location(location));
        if (confidence != null) {
            ref.put("confidence", confidence.name());
        }
        return ref;
    }

    /**
     * Feature 130 (US2): compact ArtifactRef for a composite-tool reference that carries only a flat
     * {@code sourceLocation} string (e.g. {@code ImpactHop}, flow steps) rather than a structured
     * {@link SourceLocation}. The string is parsed via {@link SourceLocationDeriver#deriveFromSourceLocation}
     * (honest precision: DERIVED_FROM_SOURCE_LOCATION / FILE_ONLY / UNKNOWN). No module is implied.
     */
    public static Map<String, Object> compactRefFromSourceLocation(
            String id, String name, String qualifiedName, String kind,
            String sourceLocation, Confidence confidence) {
        return compactRef(id, name, qualifiedName, kind, null, null,
                SourceLocationDeriver.deriveFromSourceLocation(sourceLocation), confidence);
    }

    /**
     * Build the structured {@code location} object from a (possibly null) {@link SourceLocation}.
     * Null line keys are omitted; a null location is reported honestly as UNKNOWN/NONE.
     */
    public static Map<String, Object> location(SourceLocation loc) {
        Map<String, Object> entry = new LinkedHashMap<>();
        if (loc == null) {
            entry.put("rangePrecision", RangePrecision.UNKNOWN.name());
            entry.put("coordinateSource", CoordinateSource.NONE.name());
            return entry;
        }
        if (loc.path() != null) {
            entry.put("path", loc.path());
        }
        if (loc.startLine() != null) {
            entry.put("startLine", loc.startLine());
        }
        if (loc.endLine() != null) {
            entry.put("endLine", loc.endLine());
        }
        entry.put("rangePrecision", loc.rangePrecision().name());
        entry.put("coordinateSource", loc.coordinateSource().name());
        return entry;
    }

    /**
     * Feature 512 (FR-009): the one-line text form of a location, for the CLI and Markdown renderers:
     * {@code path:start-end}, {@code path:line} for a single line, {@code path} for a file-only location, and
     * {@code unknown} when no path is known. It is the {@code path:start-end} form {@code er check-facts} prints.
     */
    public static String displayLocation(SourceLocation loc) {
        if (loc == null || loc.path() == null || loc.path().isBlank()) {
            return "unknown";
        }
        if (loc.startLine() == null) {
            return loc.path();
        }
        if (loc.endLine() == null || loc.endLine().equals(loc.startLine())) {
            return loc.path() + ":" + loc.startLine();
        }
        return loc.path() + ":" + loc.startLine() + "-" + loc.endLine();
    }

    /** The id suffix after the first {@code ':'}, or the whole id when none. */
    public static String idSuffix(String id) {
        int colon = id.indexOf(':');
        return colon < 0 ? id : id.substring(colon + 1);
    }
}
