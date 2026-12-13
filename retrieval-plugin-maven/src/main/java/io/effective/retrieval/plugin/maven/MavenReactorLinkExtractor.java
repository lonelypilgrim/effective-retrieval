package io.effective.retrieval.plugin.maven;

import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;

/**
 * Feature 155 (FR-006/007/008/009, F5/F6, G1/G3/G4/G7/G9) — derives the three reactor-internal link types
 * from a {@link ReactorModel}:
 *
 * <ul>
 *   <li>{@code aggregates}: {@code <modules>} aggregator → submodule (G1 path; missing dir/pom →
 *       {@code maven.module_pom_missing} + NO edge);</li>
 *   <li>{@code parent_of}: a child's {@code <parent>} GA matching a reactor module's resolved GA (external →
 *       {@code maven.parent_unresolved} + NO edge; NO {@code <relativePath>} follow — G9);</li>
 *   <li>{@code declares_dependency}: a reactor-internal {@code /project/dependencies/dependency} GA, deduped
 *       to ONE link per {@code (from,to)} GA pair with merged ascending-lex {@code scopes} (absent scope →
 *       {@code compile} — G3), {@code optional}=OR, {@code dependencyVersion}=first-in-order, classifier/type
 *       recorded (F5); depMgmt/BOM/exclusion → NO edge (F6/G1); self-dep → NO self-loop (G7); external →
 *       {@code maven.dependency_external} + NO edge.</li>
 * </ul>
 *
 * <p>Every link is EXACT (provable from two parsed poms) with pom-line evidence; link ids use the
 * {@code <sourceId>:<type>:<targetId>} grammar with NO scope/classifier segment (G4) — stable and
 * walk-order-independent.
 */
public final class MavenReactorLinkExtractor {

    static final String AGGREGATES = "aggregates";
    static final String PARENT_OF = "parent_of";
    static final String DECLARES_DEPENDENCY = "declares_dependency";
    private static final String PRODUCER = MavenDiagnosticCodes.PRODUCER;
    private static final String GENERATION = "artifacts-1";

    public Result extract(ReactorModel model) {
        List<Diagnostic> diagnostics = new ArrayList<>();
        List<Link> links = new ArrayList<>();
        if (model.poms().isEmpty()) {
            return new Result(List.of(), List.of());
        }

        // Deterministic order: sort poms by modulePath so dedup/first-wins + diagnostics are stable.
        List<MavenReactorReader.ParsedPom> poms = new ArrayList<>(model.poms());
        poms.sort(Comparator.comparing(MavenReactorReader.ParsedPom::modulePath));

        // Build the reactor GA → artifact id map (first-wins by sorted modulePath, matching the extractor G7),
        // and a modulePath → pom map for aggregates resolution.
        Map<String, String> gaToId = new LinkedHashMap<>();
        Map<String, MavenReactorReader.ParsedPom> byPath = new LinkedHashMap<>();
        for (MavenReactorReader.ParsedPom pom : poms) {
            byPath.put(pom.modulePath(), pom);
            if (pom.groupId() == null || pom.artifactId() == null) {
                continue;
            }
            String ga = pom.groupId() + ":" + pom.artifactId();
            gaToId.putIfAbsent(ga, ArtifactIds.mavenModule(pom.groupId(), pom.artifactId()));
        }

        for (MavenReactorReader.ParsedPom pom : poms) {
            if (pom.groupId() == null || pom.artifactId() == null) {
                continue;
            }
            String sourceId = ArtifactIds.mavenModule(pom.groupId(), pom.artifactId());
            emitAggregates(pom, byPath, gaToId, sourceId, links, diagnostics);
            emitParentOf(pom, gaToId, sourceId, links, diagnostics);
            emitDeclaresDependency(pom, gaToId, sourceId, links, diagnostics);
        }
        links.sort(Comparator.comparing(Link::id));
        return new Result(List.copyOf(links), List.copyOf(diagnostics));
    }

    private void emitAggregates(MavenReactorReader.ParsedPom pom,
            Map<String, MavenReactorReader.ParsedPom> byPath, Map<String, String> gaToId, String sourceId,
            List<Link> links, List<Diagnostic> diagnostics) {
        for (String module : pom.declaredModules()) {
            String childPath = "root".equals(pom.modulePath()) ? module : pom.modulePath() + "/" + module;
            MavenReactorReader.ParsedPom child = byPath.get(childPath);
            if (child == null || child.groupId() == null || child.artifactId() == null) {
                diagnostics.add(diagnostic(MavenDiagnosticCodes.MODULE_POM_MISSING, DiagnosticSeverity.WARN,
                        "Declared <module> has no resolvable pom; no aggregates edge: " + childPath,
                        pom.pomPath(), Map.of("modulePath", pom.modulePath(), "module", module)));
                continue;
            }
            String targetId = gaToId.get(child.groupId() + ":" + child.artifactId());
            links.add(link(sourceId, AGGREGATES, targetId, "Maven reactor aggregates " + module,
                    Map.of(), pom));
        }
    }

    private void emitParentOf(MavenReactorReader.ParsedPom pom, Map<String, String> gaToId, String sourceId,
            List<Link> links, List<Diagnostic> diagnostics) {
        String parentGa = pom.parentGa();
        if (parentGa == null) {
            return;
        }
        String parentId = gaToId.get(parentGa);
        if (parentId == null) {
            diagnostics.add(diagnostic(MavenDiagnosticCodes.PARENT_UNRESOLVED, DiagnosticSeverity.INFO,
                    "Parent GA is not a reactor module; no parent_of edge: " + parentGa, pom.pomPath(),
                    Map.of("modulePath", pom.modulePath(), "parentGa", parentGa)));
            return;
        }
        if (parentId.equals(sourceId)) {
            return; // a module cannot parent itself
        }
        links.add(link(parentId, PARENT_OF, sourceId, "Maven parent_of " + parentGa, Map.of(), pom));
    }

    private void emitDeclaresDependency(MavenReactorReader.ParsedPom pom, Map<String, String> gaToId,
            String sourceId, List<Link> links, List<Diagnostic> diagnostics) {
        // Aggregate per (to) GA pair: merged scopes (distinct, ascending-lex), optional OR, first version,
        // recorded type/classifier (F5/G3). Walk-order-independent via the TreeSet + first-in-sorted-pom order.
        Map<String, DepAccumulator> byTarget = new LinkedHashMap<>();
        Set<String> externalReported = new LinkedHashSet<>();
        for (MavenReactorReader.ParsedDependency dep : pom.dependencies()) {
            String ga = dep.groupId() + ":" + dep.artifactId();
            String targetId = gaToId.get(ga);
            if (targetId == null) {
                if (externalReported.add(ga)) {
                    diagnostics.add(diagnostic(MavenDiagnosticCodes.DEPENDENCY_EXTERNAL, DiagnosticSeverity.INFO,
                            "Dependency GA is not a reactor module; no declares_dependency edge: " + ga,
                            pom.pomPath(), Map.of("modulePath", pom.modulePath(), "dependencyGa", ga)));
                }
                continue;
            }
            if (targetId.equals(sourceId)) {
                continue; // self-dependency → NO self-loop (G7)
            }
            byTarget.computeIfAbsent(targetId, k -> new DepAccumulator()).add(dep);
        }
        for (Map.Entry<String, DepAccumulator> entry : byTarget.entrySet()) {
            DepAccumulator acc = entry.getValue();
            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("scopes", List.copyOf(acc.scopes));
            fields.put("optional", acc.optional);
            if (acc.dependencyVersion != null) {
                fields.put("dependencyVersion", acc.dependencyVersion);
            }
            if (acc.type != null) {
                fields.put("type", acc.type);
            }
            if (acc.classifier != null) {
                fields.put("classifier", acc.classifier);
            }
            links.add(link(sourceId, DECLARES_DEPENDENCY, entry.getKey(),
                    "Maven declares_dependency on " + entry.getKey(), fields, pom));
        }
    }

    private static Link link(String sourceId, String type, String targetId, String reason,
            Map<String, Object> fields, MavenReactorReader.ParsedPom pom) {
        // Feature 338: (1, 1) is a whole-file placeholder — this extractor never located the
        // <dependency>/<parent>/<module> element's line, it only knows which pom declared it.
        Evidence evidence = new Evidence(PRODUCER, pom.pomPath(), 1, 1,
                "<artifactId>" + pom.artifactId() + "</artifactId>", reason, Confidence.EXACT,
                EvidencePrecision.FILE_LEVEL);
        return new Link(MavenModuleFields.linkId(sourceId, type, targetId), sourceId, targetId, type,
                Confidence.EXACT, reason, Map.copyOf(fields), PRODUCER, GENERATION, List.of(evidence));
    }

    private static Diagnostic diagnostic(String code, DiagnosticSeverity severity, String message,
            String sourceLocation, Map<String, Object> details) {
        return new Diagnostic(code, severity, message, List.of(), sourceLocation, List.of(),
                "Inspect the pom.xml dependency/parent/module declarations.", GENERATION, PRODUCER, details);
    }

    /** Accumulates the merged fields for one deduped {@code (from,to)} dependency pair (F5/G3). */
    private static final class DepAccumulator {
        private final Set<String> scopes = new TreeSet<>(); // ascending-lex distinct
        private boolean optional;
        private String dependencyVersion; // first contributor's raw version (in sorted-pom/doc order)
        private String type;
        private String classifier;

        void add(MavenReactorReader.ParsedDependency dep) {
            scopes.add(dep.scope());
            optional = optional || dep.optional();
            if (dependencyVersion == null && dep.version() != null) {
                dependencyVersion = dep.version();
            }
            if (type == null && dep.type() != null) {
                type = dep.type();
            }
            if (classifier == null && dep.classifier() != null) {
                classifier = dep.classifier();
            }
        }
    }

    public record Result(List<Link> links, List<Diagnostic> diagnostics) {
        public Result {
            links = List.copyOf(links == null ? List.of() : links);
            diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
        }
    }
}
