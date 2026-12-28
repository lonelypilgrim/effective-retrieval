package io.effective.retrieval.plugin.jpa;

import io.effective.retrieval.core.api.model.PluginDocumentation;
import io.effective.retrieval.core.api.model.PluginDocumentationSection;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDependency;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.plugin.RoleClassifier;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class JpaHibernateRetrievalPlugin implements RetrievalPlugin, io.effective.retrieval.core.api.plugin.ServiceSyntax.Tables {
    @Override public java.util.Optional<Location> explicitTable(io.effective.retrieval.core.api.model.Artifact entity,
                                                               String source,String tableId) {
        return explicitTable(entity,source,tableId,null);
    }
    private static boolean indexedWildcard(com.github.javaparser.ast.CompilationUnit unit,
                                            java.util.function.Predicate<String> indexed) {
        if (indexed==null || unit.findAll(com.github.javaparser.ast.body.TypeDeclaration.class).stream()
                .anyMatch(t->"Table".equals(t.getNameAsString()))) return false;
        String provider=null;
        boolean lombok=false;
        int stars=0;
        for(var imp:unit.getImports()) {
            if (!imp.isAsterisk()) continue;
            if (imp.isStatic()) return false;
            stars++;
            String pkg=imp.getNameAsString();
            if ("java.util".equals(pkg)) continue;
            if ("lombok".equals(pkg)) {
                lombok=true;
                continue;
            }
            if (provider!=null || !("javax.persistence".equals(pkg) || "jakarta.persistence".equals(pkg))) return false;
            provider=pkg+".Table";
        }
        // Only the exact two-star combination adds the Lombok namespace.
        if (provider==null || (lombok && stars!=2)) return false;
        String local=unit.getPackageDeclaration().map(p->p.getNameAsString()+".").orElse("")+"Table";
        for(String kind:List.of("java.class:","java.interface:","java.enum:","java.annotation:","java.record:"))
            if (indexed.test(kind+local) || indexed.test(kind+provider)
                    || (lombok && indexed.test(kind+"lombok.Table"))) return false;
        return true;
    }
    @Override public java.util.Optional<Location> explicitTable(Artifact entity,String source,String tableId,
                                                               java.util.function.Predicate<String> indexed) {
        return tablePosition(entity,source,tableId,indexed,false).map(Spelling::location);
    }
    @Override public java.util.Optional<Location> explicitTableLiteral(Artifact entity,String source,String tableId,
                                                                      java.util.function.Predicate<String> indexed) {
        return spelling(entity,source,tableId,indexed).map(Spelling::location);
    }
    @Override public java.util.Optional<Spelling> spelling(Artifact entity,String source,String tableId,
                                                            java.util.function.Predicate<String> indexed) {
        return tablePosition(entity,source,tableId,indexed,true);
    }
    private java.util.Optional<Spelling> tablePosition(Artifact entity,String source,String tableId,
                                                        java.util.function.Predicate<String> indexed,boolean literal) {
        if (source.contains("\\u") || !entity.producer().equals(descriptor().id())) return java.util.Optional.empty();
        var parsed=new com.github.javaparser.JavaParser(new com.github.javaparser.ParserConfiguration()
                .setLanguageLevel(com.github.javaparser.ParserConfiguration.LanguageLevel.JAVA_17)).parse(source);
        if (!parsed.isSuccessful()) return java.util.Optional.empty();
        var unit=parsed.getResult().orElseThrow();
        if (unit.getTypes().size()!=1 || !(unit.getType(0) instanceof com.github.javaparser.ast.body.ClassOrInterfaceDeclaration type)
                || type.isInterface() || type.getFullyQualifiedName().filter(q->entity.id().equals("jpa.entity:"+q)).isEmpty())
            return java.util.Optional.empty();
        var tables=type.getAnnotations().stream().filter(a->a.getName().getIdentifier().equals("Table")).toList();
        if (tables.size()!=1 || !tables.getFirst().isNormalAnnotationExpr()) return java.util.Optional.empty();
        var tag=tables.getFirst().asNormalAnnotationExpr();
        String qualified=tag.getNameAsString();
        if (qualified.equals("Table")) {
            var imports=unit.getImports().stream().filter(i->!i.isAsterisk() && i.getName().getIdentifier().equals("Table")).toList();
            if (!imports.isEmpty()) {
                if (imports.size()!=1 || imports.getFirst().isStatic() || imports.getFirst().getName().getQualifier().isEmpty()) return java.util.Optional.empty();
                qualified=imports.getFirst().getNameAsString();
            } else if (!indexedWildcard(unit,indexed)) return java.util.Optional.empty();
        }
        if (!qualified.equals("Table") && !qualified.equals("jakarta.persistence.Table") && !qualified.equals("javax.persistence.Table"))
            return java.util.Optional.empty();
        var names=tag.getPairs().stream().filter(p->p.getNameAsString().equals("name")).toList();
        if (names.size()!=1 || !names.getFirst().getValue().isStringLiteralExpr()) return java.util.Optional.empty();
        String name=names.getFirst().getValue().asStringLiteralExpr().getValue();
        if (!name.matches("[a-zA-Z_][a-zA-Z_0-9]*") || !tableId.equals(
                "db.table:catalog=@missing;schema=@missing;table=u:"+name.toUpperCase(java.util.Locale.ROOT)))
            return java.util.Optional.empty();
        var position=new Location(type.getName().getBegin().get().line,
                (literal?names.getFirst().getValue():tag).getBegin().get().line);
        return java.util.Optional.of(new Spelling(position,name));
    }
    /**
     * Feature 377 / ROADMAP #262 — this plugin's OWN documentation, declared on its descriptor.
     *
     * <p>Feature 372 parked these bodies in {@code retrieval-mcp}'s
     * {@code mcp/plugin-docs/sections.json} with a named removal condition: "delete this file when
     * plugins declare their own {@link PluginDocumentation} in their descriptor". This is that
     * deletion. Bodies are byte-identical to the resource; nothing was authored, reworded or added.
     *
     * <p>{@code sourcePath} is deliberately EMPTY. The content is authored here, so there is no file
     * to cite, and an invented path would be exactly the fabricated metadata feature 372 removed from
     * {@code get_plugin_info}. Neither {@code title} nor {@code sourcePath} is served today.
     */
    private static final List<PluginDocumentation> DOCUMENTATION = List.of(
            new PluginDocumentation("jpa-hibernate", List.of(
                    new PluginDocumentationSection("route-to-table-hibernate", "Route to table (Hibernate)", "",
                            "Hibernate route-to-table playbook: entity maps_to links target canonical qualified db.table IDs; schema/catalog values are identity components, not deferred diagnostics."))));

    private static final PluginDescriptor DESCRIPTOR = new PluginDescriptor(
            "jpa-hibernate",
            "0.1.2",
            List.of(new PluginDependency("PLUGIN", "java-source", "[0.1.0,1.0.0)", false, "")),
            List.of(new PluginDependency("CAPABILITY", "sql.schema-model", "", true, "Skip schema-qualified table validation")),
            List.of("jpa.entity", "db.table"),
            // Feature 202: references_entity (java.class -> jpa.entity, EXACT) is the INCOMING usage edge
            // that makes `impact jpa.entity:X` non-empty; maps_to (entity -> table) is unchanged.
            List.of("maps_to", "references_entity"),
            List.of(
                    JpaExtractionDiagnosticCodes.TABLE_QUALIFIER_DIVERGENCE,
                    JpaExtractionDiagnosticCodes.PARSE_FAILED,
                    JpaExtractionDiagnosticCodes.READ_FAILED,
                    JpaExtractionDiagnosticCodes.SOURCE_ROOT_MISSING,
                    JpaExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK,
                    JpaExtractionDiagnosticCodes.ANNOTATION_UNSUPPORTED,
                    JpaExtractionDiagnosticCodes.ANNOTATION_UNVERIFIED,
                    JpaExtractionDiagnosticCodes.RELATIONSHIP_UNRESOLVED,
                    JpaExtractionDiagnosticCodes.SCHEMA_QUALIFIED_TABLE_DEFERRED,
                    JpaExtractionDiagnosticCodes.EVIDENCE_MISSING,
                    JpaExtractionDiagnosticCodes.EVIDENCE_REDUCED_PRECISION,
                    JpaExtractionDiagnosticCodes.XML_MISSING_REQUIRED_ATTRIBUTE,
                    // Feature 517 (FR-005): an unfoldable string attribute.
                    JpaExtractionDiagnosticCodes.ATTRIBUTE_UNRESOLVED,
                    // Feature 099: shared PluginRootResolver / path-aware acceptance codes.
                    "jpa-hibernate.malformed_settings",
                    "jpa-hibernate.no_roots_match",
                    "jpa-hibernate.unsafe_path",
                    // Feature 100 FR-013: unknown-key diagnostic.
                    "jpa-hibernate.unknown_setting",
                    // Feature 122 (D8): persistence-API version-axis diagnostic codes.
                    JpaVersionDiagnosticCodes.FRAMEWORK_VERSION_AMBIGUOUS,
                    JpaVersionDiagnosticCodes.FRAMEWORK_VERSION_UNKNOWN,
                    JpaVersionDiagnosticCodes.FRAMEWORK_VERSION_CONFLICT
            ),
            List.of(),
            List.of(),
            DOCUMENTATION,
            List.of(),
            List.of(),
            List.of(),
            // Feature 162 (FR-005/D4): PER_FILE_SAFE — both extractors honor accepts() for the file
            // being processed; same-file only (MappedSuperclass/embeddable inspects the entity's OWN
            // annotations; withMaterializedTables derives db.table from that same entity).
            List.of(io.effective.retrieval.core.api.plugin.IncrementalCapabilities.PER_FILE_SAFE),
            // Feature 100 FR-007: self-describing config schema.
            // jpa-hibernate.filePatterns governs the HBM walk ONLY (D-2); the *.java entity walk is locked.
            List.of(
                    new PluginConfigKey("filePatterns", "list<string>",
                            List.of("*.hbm.xml"),
                            "File name glob patterns for HBM XML mapping files. Governs the " +
                            "Hibernate mapping walk ONLY (D-2). The *.java entity walk is " +
                            "a locked default and not user-overridable in v1. CASE-INSENSITIVE."))
    );

    private final JpaEntityExtractor jpaEntityExtractor = new JpaEntityExtractor();
    private final HibernateMappingArtifactExtractor hibernateMappingExtractor = new HibernateMappingArtifactExtractor();
    private final JpaEntityToTableLinkExtractor linkExtractor = new JpaEntityToTableLinkExtractor();
    // Feature 202: the incoming references_entity (java.class -> jpa.entity) usage edge.
    private final JpaEntityUsageLinkExtractor entityUsageLinkExtractor = new JpaEntityUsageLinkExtractor();
    private final JpaArchitecturalRoleClassifier roleClassifier = new JpaArchitecturalRoleClassifier();

    @Override
    public PluginDescriptor descriptor() {
        return DESCRIPTOR;
    }

    @Override
    public List<ArtifactExtractor> artifactExtractors() {
        return List.of(
                // Feature 122: stamp the persistence-API version band onto each jpa.entity (in the
                // context-wired extract path) BEFORE materializing db.table artifacts, so the entity
                // carries versionBand/versionConfidence/frameworkDecisionId and the table carries none.
                (projectRoot, context) -> withMaterializedTables(jpaEntityExtractor.extract(projectRoot, context)),
                (projectRoot, context) -> withMaterializedTables(hibernateMappingExtractor.extract(projectRoot, context))
        );
    }

    /**
     * Feature 122 (FR-012, D7): the plugin-supplied DATA for the core dedup conflict hook. When two
     * same-id {@code jpa.entity} artifacts carry differing opaque {@code versionBand} values, the
     * coordinator rewrites the survivor to {@code jpa-conflict} and registers a path-scope conflict
     * using these constants — core never names {@code jpa-*}. Wired in US1 so the plan is exposed and
     * the descriptor advertises the conflict code; the cross-id behavior is exercised in US2.
     */
    @Override
    public java.util.Optional<io.effective.retrieval.core.api.version.VersionConflictPlan> versionConflictPlan() {
        return java.util.Optional.of(new io.effective.retrieval.core.api.version.VersionConflictPlan(
                PersistenceApiAxisResolver.BAND_CONFLICT,
                io.effective.retrieval.core.api.model.Confidence.HEURISTIC,
                PersistenceApiAxisResolver.PLUGIN_ID,
                PersistenceApiAxisResolver.FRAMEWORK_ID,
                PersistenceApiAxisResolver.AXIS,
                JpaVersionDiagnosticCodes.FRAMEWORK_VERSION_CONFLICT));
    }

    /**
     * Feature 102: append one {@code db.table} artifact per distinct mapped table identity, derived
     * from the {@code jpa.entity} artifacts (which already carry the table identity). Emission lives at
     * the plugin boundary so the low-level extractors keep their {@code jpa.entity}-only contract.
     * Multiple entities sharing one identity collapse here; cross-producer (SQL) convergence happens
     * via the coordinator's exact-id dedup.
     */
    private List<Artifact> withMaterializedTables(List<Artifact> artifacts) {
        Map<String, Artifact> tablesById = new LinkedHashMap<>();
        for (Artifact artifact : artifacts) {
            if ("jpa.entity".equals(artifact.kind()) && artifact.fields().containsKey("tableId")) {
                Artifact table = JpaTableArtifactFactory.tableArtifactFromEntity(artifact);
                if (table != null) {
                    tablesById.putIfAbsent(table.id(), table);
                }
            }
        }
        if (tablesById.isEmpty()) {
            return artifacts;
        }
        List<Artifact> combined = new ArrayList<>(artifacts);
        combined.addAll(tablesById.values());
        return List.copyOf(combined);
    }

    @Override
    public List<LinkExtractor> linkExtractors() {
        return List.of(linkExtractor, entityUsageLinkExtractor);
    }

    @Override
    public List<RoleClassifier> roleClassifiers() {
        return List.of(roleClassifier);
    }
}
