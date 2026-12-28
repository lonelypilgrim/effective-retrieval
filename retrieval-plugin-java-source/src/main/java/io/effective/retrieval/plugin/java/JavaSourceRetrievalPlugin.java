package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.PluginDocumentation;
import io.effective.retrieval.core.api.model.PluginDocumentationSection;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.ArtifactIds;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.EdgeTypeDeclaration;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.MigrationRiskFields;
import io.effective.retrieval.core.api.model.claims.NegativeClaimPosture;
import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.structural.Cardinality;
import io.effective.retrieval.core.api.model.structural.MatchStyle;
import io.effective.retrieval.core.api.model.structural.StructuralAttribute;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.plugin.RoleClassifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;

public class JavaSourceRetrievalPlugin implements RetrievalPlugin, io.effective.retrieval.core.api.plugin.StatementProvider, io.effective.retrieval.core.api.plugin.DeclarationAnchorProvider,
        io.effective.retrieval.core.api.plugin.InvocationProvider, io.effective.retrieval.core.api.plugin.ServiceSyntax,
        io.effective.retrieval.core.api.plugin.ServiceSyntax.Generic {
    @Override public boolean qualifiedObservation(Artifact method,String source,Use use,
                                                   io.effective.retrieval.core.api.model.Evidence e) {
        if (use.ambiguous() || source.contains("\\u") || !method.sourceLocation().equals(e.sourcePath())
                || e.snippet()==null || !e.snippet().startsWith("this."+use.field()+"."+use.operation()+"(")) return false;
        var m=new JavaInvocation().method(method,source);
        if (m==null || !Integer.valueOf(use.line()).equals(e.lineStart()) || e.lineEnd()==null) return false;
        var calls=m.findAll(com.github.javaparser.ast.expr.MethodCallExpr.class);
        var matches=calls.stream().filter(c->c.getBegin().orElseThrow().line<=e.lineEnd()
                && c.getEnd().orElseThrow().line>=use.line()).toList();
        if (matches.size()!=1) return false;
        var call=matches.getFirst();
        var pos=call.getName().getBegin().orElseThrow();
        return pos.line==use.line() && call.getBegin().orElseThrow().line==use.line()
                && call.getEnd().orElseThrow().line==e.lineEnd()
                && call.getNameAsString().equals(use.operation()) && e.snippet().equals(call.toString())
                && source.lines().skip(pos.line-1).findFirst().orElseThrow().codePointCount(0,pos.column-1)+1==use.column();
    }
    @Override public java.util.Optional<Binding> bind(String method, TypeSource port, TypeSource contract, TypeSource impl,
                                                      TypeSource base, java.util.Optional<TypeSource> parent, Predicate<String> exists) {
        return GenericBinding.bind(method,port,contract,impl,base,parent,exists);
    }
    @Override public boolean accepts(Binding binding,TypeSource repository,Predicate<String> exists) {
        return GenericBinding.accepts(binding,repository,exists);
    }
    @Override public boolean unary(io.effective.retrieval.core.api.model.Artifact method,String source,Use site) {
        var m=new JavaInvocation().method(method,source);
        return m!=null && m.findAll(com.github.javaparser.ast.expr.MethodCallExpr.class).stream()
                .anyMatch(c->c.getNameAsString().equals(site.operation()) && c.getArguments().size()==1
                        && c.getName().getBegin().orElseThrow().line==site.line());
    }
    @Override public java.util.Optional<io.effective.retrieval.core.api.plugin.EmbeddingProjection> embedding() {
        return java.util.Optional.of(new io.effective.retrieval.core.api.plugin.EmbeddingProjection() {
            public String kind() {return "java.method";}
            public String revision() {return "source-v1";}
            public String compact(io.effective.retrieval.core.api.model.Artifact a) {
                return a.sourceLocation()+"\n"+a.qualifiedName();
            }
            public String prepare(io.effective.retrieval.core.api.model.Artifact a,String body,String generation) {
                String name=a.name(),q=a.qualifiedName();
                int split=q.indexOf('#');
                if (split<=0 || !q.startsWith("#"+name+"(",split) || !q.endsWith(")")
                        || !"artifacts-1".equals(a.generationId()) || body.isBlank()) throw new IllegalArgumentException();
                String type=q.substring(0,split);
                String owner=type.substring(type.lastIndexOf('.')+1);
                if (owner.isBlank()) throw new IllegalArgumentException();
                return a.sourceLocation()+":"+owner+"."+name+"()\nclass "+owner+":\n"+body.stripTrailing();
            }
        });
    }
    @Override public java.util.List<Use> receiverUses(io.effective.retrieval.core.api.model.Artifact method,
                                                      String source, Predicate<String> exists) {
        return ServiceMembers.inspect(method,source,exists,false).filter(Member::concrete)
                .map(Member::uses).orElse(java.util.List.of());
    }
    @Override public java.util.Optional<Dispatch> dispatch() { return java.util.Optional.of(new DispatchSyntax()); }
    @Override public java.util.Optional<Member> inspect(io.effective.retrieval.core.api.model.Artifact method,String source,Predicate<String> exists) {
        return ServiceMembers.inspect(method,source,exists);
    }
    @Override public io.effective.retrieval.core.api.plugin.InvocationProvider forRequest() { return new JavaInvocation(); }
    @Override public TestRole testRole(Artifact caller,String source,Artifact target,Token token,boolean checked) {
        return forRequest().testRole(caller,source,target,token,checked);
    }
    @Override public java.util.Set<String> annotationNames(io.effective.retrieval.core.api.model.Artifact method,String source) {
        return forRequest().annotationNames(method,source);
    }
    @Override public int methodLine(io.effective.retrieval.core.api.model.Artifact method,String source) {
        return forRequest().methodLine(method,source);
    }
    @Override public java.util.List<Token> invocations(io.effective.retrieval.core.api.model.Artifact caller,String source,
            io.effective.retrieval.core.api.model.Artifact target,io.effective.retrieval.core.api.model.Link edge) {
        return forRequest().invocations(caller,source,target,edge);
    }
    @Override public boolean owns(String id) {return id.startsWith("java.method:");}
    @Override public Result locate(String id,String text,int start,String query) {
        return JavaInvocationWindow.locate(id,text,start,query);
    }
    @Override public int declarationLine(String id,String text,int start) {
        return JavaDeclarationAnchor.line(id,text,start);
    }

    private static final String PRODUCER = "java-source";
    private static final String ARTIFACT_GENERATION_ID = "artifacts-1";
    private static final String MIGRATION_RISK_RULE_KEY = "java.deprecated-declaration";
    private static final String JDK_DEPRECATED = "java.lang.Deprecated";
    // Feature 241 (T044/RC-006): per-code sample cap for high-cardinality recall/ASM diagnostics,
    // matching the established java-source convention (FALLBACK_DIAGNOSTIC_SAMPLE_LIMIT = 10).
    private static final int HIGH_CARDINALITY_SAMPLE_LIMIT = 10;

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
     *
     * <p><b>The ids below are declared OUT OF ALPHABETICAL ORDER on purpose.</b> The advertised order
     * is sorted ascending (FR-018a) while {@code PluginLifecycleService} flattens in DECLARATION
     * order; both are contracts. Declaring alphabetically here would let a list-equality test pass by
     * accident and leave the sort step untested (SC-008).
     */
    private static final List<PluginDocumentation> DOCUMENTATION = List.of(
            new PluginDocumentation("java-source", List.of(
                    new PluginDocumentationSection("route-to-table-java", "Route to table (Java)", "",
                            "route-to-table-java: Java handler to persistence (workflow.route_to_table)\nEvidence: source_path, line_range, rank, score\nDiagnostics: retrieval.bm25_false_positive_risk\nBounds: max_response_size=32768\n"),
                    new PluginDocumentationSection("overview", "Overview", "",
                            "Java source retrieval model: classes, methods, calls, and invokes."),
                    new PluginDocumentationSection("playbooks", "Playbooks", "",
                            "route-to-table-java: Java handler to persistence (workflow.route_to_table)"))));

    private static final PluginDescriptor DESCRIPTOR = new PluginDescriptor(
            "java-source",
            // Feature 471: 0.1.4 -> 0.1.5 (470 took 0.1.4). An unimported java.lang name no longer links to a
            // project homonym, so an index from an older version must be rebuilt (FR-006).
            // Feature 476: 0.1.5 -> 0.1.6. A partially qualified member type (Outer.Inner) now resolves on the
            // calls path, so an older index lacks those links and must be rebuilt.
            // Feature 499: 0.1.6 -> 0.1.7. external.java.type is emitted as one contribution per referencing
            // file; an older cache holds the once-per-run record under its owner only, so it must be rebuilt.
            // Feature 519: 0.1.7 -> 0.1.8. A local or anonymous-body type is stored under its enclosing types
            // (pkg.Outer.Local, not pkg.Local), so an older index carries ids no new link names and is rebuilt.
            // Feature 587: reindex to include calls whose immediate receiver is a named creation.
            // Feature 620: rebuild to capture implicit calls to exact primitive overloads.
            "0.1.15",
            List.of(),
            List.of(),
            List.of(
                    "java.class",
                    "java.interface",
                    "java.enum",
                    "java.record",
                    "java.annotation",
                    "java.method",
                    "java.constructor",
                    "java.field",
                    "java.enum_constant",
                    "java.record_component",
                    "java.annotation_member",
                    MigrationRiskFields.KIND,
                    // Feature 348 (ROADMAP #185): a type this repository references and does not
                    // declare. Appended so the existing prefix stays byte-stable.
                    JavaExternalBoundaryFields.KIND
            ),
            List.of("calls", JavaDeclaresLinkExtractor.LINK_TYPE, MigrationRiskFields.HAS_RISK,
                    JavaInheritanceLinkExtractor.EXTENDS, JavaInheritanceLinkExtractor.IMPLEMENTS,
                    JavaInheritanceLinkExtractor.OVERRIDES,
                    // Feature 348: MUST also appear in edgeTypeDeclarations() below — the derivation
                    // from this list is all-or-nothing, so a type declared in only one of the two is
                    // silently absent from the registry with nothing failing.
                    JavaExternalBoundaryFields.EXITS_REPOSITORY,
                    // Feature 490: also in edgeTypeDeclarations(), for the same all-or-nothing reason.
                    JavaTypeReferenceLinkExtractor.LINK_TYPE),
            List.of(
                    JavaExtractionDiagnosticCodes.SOURCE_ROOT_FALLBACK,
                    JavaExtractionDiagnosticCodes.SOURCE_ROOT_MISSING,
                    JavaExtractionDiagnosticCodes.PARSE_FAILURE,
                    JavaExtractionDiagnosticCodes.READ_FAILURE,
                    JavaExtractionDiagnosticCodes.TRAVERSAL_FAILURE,
                    JavaExtractionDiagnosticCodes.REDUCED_EVIDENCE_PRECISION,
                    JavaExtractionDiagnosticCodes.UNSUPPORTED_CONSTRUCT,
                    JavaExtractionDiagnosticCodes.UNRESOLVED_PROJECT_REFERENCE,
                    JavaExtractionDiagnosticCodes.AMBIGUOUS_CALL_REFERENCE,
                    JavaExtractionDiagnosticCodes.CALL_RESOLUTION_FALLBACK,
                    JavaExtractionDiagnosticCodes.CALL_EVIDENCE_REDUCED_PRECISION,
                    JavaExtractionDiagnosticCodes.CALL_RECEIVER_UNRESOLVED,
                    JavaExtractionDiagnosticCodes.EXTERNAL_DEPENDENCY_TARGET,
                    // Feature 273 (CG1): honest inheritance-edge drop diagnostics (link-extraction time).
                    JavaInheritanceLinkExtractor.SUPERTYPE_UNRESOLVED,
                    JavaInheritanceLinkExtractor.OVERRIDE_TARGET_UNRESOLVED,
                    // Feature 100 FR-013: unknown-key diagnostic.
                    "java-source.unknown_setting",
                    // Feature 490: references_type refusal and obscuring summaries (setting on only).
                    JavaTypeReferenceLinkExtractor.REFUSED,
                    JavaTypeReferenceLinkExtractor.OBSCURED,
                    JavaTypeReferenceLinkExtractor.EXTRACTION_FAILURE
            ),
            List.of(),
            List.of(),
            DOCUMENTATION,
            List.of(),
            List.of(),
            List.of(),
            // Feature 157 (FR-012): java-source is per-file-safe — both the artifact extractor
            // (JavaSourceArtifactExtractor.javaFiles gates on accept.test) and the link extractor
            // (JavaCallLinkExtractor.javaFiles gates on context.accepts) emit only for the file being
            // processed, so the incremental re-index may skip re-extraction of unchanged files.
            // Feature 163 (FR-004): java-source also declares BOUNDED_RELINK_SAFE — it owns a source-file-
            // local re-parsing link emitter (JavaCallLinkExtractor) whose full-tree re-parse the incremental
            // path may bound to a resolution-aware closure. The per-extractor marker
            // (LinkExtractor.boundedRelinkSafe) gates the actual bounding so the artifact-driven
            // declares/has_risk extractors keep unconditional re-link-all (RISK-2).
            List.of(io.effective.retrieval.core.api.plugin.IncrementalCapabilities.PER_FILE_SAFE,
                    io.effective.retrieval.core.api.plugin.IncrementalCapabilities.BOUNDED_RELINK_SAFE),
            // Feature 100 T037/FR-007: LOCKED *.java default — no user override in v1 (C-1).
            List.of(
                    new PluginConfigKey("filePatterns", "list<string>",
                            "*.java",
                            "File name glob pattern for Java source files. LOCKED to *.java in v1 " +
                            "(not user-overridable). Declared for discoverability only."),
                    // Feature 490 (FR-019): the references_type link. A switch: on/off or true/false.
                    new PluginConfigKey(JavaSourceSettings.REFERENCES_TYPE_KEY, "switch",
                            JavaSourceSettings.REFERENCES_TYPE_DEFAULT ? "on" : "off",
                            "Emit references_type links: one per dependent type and the in-repo type it names, by site "
                                    + "kind (field, parameter, return, local, new, cast, annotation, import, ...), with "
                                    + "the members holding the sites. On by default; off restores the pre-490 index.")),
            // Feature 178/321: edgeTypeDeclarations — now EXPLICIT (see edgeTypeDeclarations()).
            edgeTypeDeclarations(),
            // Feature 272 (T020): the plugin-declared structural-attribute schema. All confidence=EXACT
            // (parsed declarations). The attr.<key> field names are the leaf keys below.
            structuralAttributes()
    );

    /**
     * Feature 321 (FR-018/T034): the per-edge-type declarations, carrying each type's
     * {@link NegativeClaimPosture} — whether ABSENCE of one of these links licenses a negative
     * conclusion about the program, or only about what was extracted.
     *
     * <p><strong>Every type must be listed here, not just the ones with something to say.</strong>
     * {@code PluginDescriptor.edgeTypeDeclarations()} derives bare-name declarations from
     * {@code linkTypes()} ONLY when this list is empty — so a partial list silently drops the
     * omitted types out of the registry entirely. {@code ClosedPostureDeclarationTest} pins that.
     *
     * <p><strong>NOTHING here is CLOSED.</strong> The spec planned {@code declares}, {@code extends}
     * and {@code implements}; all three were refuted by the shipped extractors, the last of them by
     * the final review. {@code declares} looked defensible — an exact-FQN lookup off the same parse —
     * until the nested-type hole below. That is the measured answer for this producer today: no
     * relation it owns enumerates its domain completely, so none licenses a negative conclusion about
     * the program.
     *
     * <p><strong>The {@code extends}/{@code implements} premise is REFUTED by this plugin's own
     * shipped behaviour</strong>
     * (feature 321 evidence.md; {@code JavaInheritanceLinkExtractorEdgeTest
     * .ambiguousSimpleNameTakesHonestyPathNoGuess}). {@link TypeResolver} deliberately returns no
     * resolution — and {@link JavaInheritanceLinkExtractor} therefore mints no edge — when a written
     * supertype name is an ambiguous simple name with two reachable project candidates, or when its
     * single candidate fails the same-package/import reachability gate. In both cases the supertype
     * IS in the index and the inheritance relation IS real, and there is still no edge. That is a
     * correct honesty path for edge minting and a disqualifying hole for a completeness claim: a
     * CLOSED posture there would convert "the resolver declined to guess" into "the program does not
     * do this".
     *
     * <p>{@code declares} is different in kind. It is an exact-FQN map lookup from each member's
     * {@code containingType} — populated by the same artifact factory from the same parse — with no
     * name resolution, no ambiguity gate and no reachability gate. Its only skip is a member whose
     * containing type was not extracted, and in that case the type is absent from the index, so a
     * claim naming it returns {@code SUBJECT_NOT_FOUND} and the posture never applies. The one
     * residual narrowing is documented rather than hidden: on duplicate type FQNs the extractor is
     * first-wins, so members of a shadowed duplicate attach to the first copy.
     *
     * <p>Confidence classes are the extractors' REAL literals, never a guess: {@code varies} where a
     * type spans bands ({@code calls} EXACT/INFERRED/HEURISTIC; {@code extends}/{@code implements}
     * EXACT source-derived vs INFERRED bytecode-confirmed), a pinned band where it does not.
     */
    private static List<EdgeTypeDeclaration> edgeTypeDeclarations() {
        return List.of(
                // Reflection and unmodelled dynamic dispatch escape extraction by construction.
                frozen("calls", NegativeClaimPosture.OPEN),
                // NESTED TYPES GET NO `declares` EDGE, so this cannot claim completeness either.
                // JavaDeclaresLinkExtractor mints only for MEMBER_KINDS (:36-38), which excludes all
                // five TYPE_KINDS, and JavaDeclarationArtifactFactory gives a nested type baseFields
                // (no containingType) rather than baseMemberFields. Verified on the real corpus:
                // `java.class:org.openmrs.FormField.DefaultComparator` is indexed and has ZERO
                // incoming `declares`. Under CLOSED, `FormField declares DefaultComparator` answered
                // NOT_IN_GRAPH / "absence means absence" -- a false closed-world statement about a
                // construct present in essentially every Java codebase, which is the exact harm
                // FR-018 exists to prevent. Minting outer->nested edges would change the GRAPH and is
                // a different feature; until then the honest posture is OPEN.
                frozen(JavaDeclaresLinkExtractor.LINK_TYPE, NegativeClaimPosture.OPEN),
                // Rule-driven: absence means no RULE matched, never that no risk exists.
                frozen(MigrationRiskFields.HAS_RISK, NegativeClaimPosture.OPEN),
                // Dropped on ambiguous / unreachable supertype names that ARE in the index.
                frozen(JavaInheritanceLinkExtractor.EXTENDS, NegativeClaimPosture.OPEN),
                // Same resolver, same hole.
                frozen(JavaInheritanceLinkExtractor.IMPLEMENTS, NegativeClaimPosture.OPEN),
                // Walks the resolved ancestry, so it inherits extends/implements' resolution hole.
                frozen(JavaInheritanceLinkExtractor.OVERRIDES, NegativeClaimPosture.OPEN),
                // Feature 348: absence means the extractor found no qualifying declared type in the
                // seven positions it reads — never that the type reaches nothing outside the
                // repository. Local variables alone put a whole reference class out of range.
                frozen(JavaExternalBoundaryFields.EXITS_REPOSITORY, NegativeClaimPosture.OPEN),
                // Feature 490: refusals (ambiguous, fallback-only, external, obscured) are absences by design.
                frozen(JavaTypeReferenceLinkExtractor.LINK_TYPE, NegativeClaimPosture.OPEN));
    }

    /**
     * A declaration carrying the v1 FROZEN metadata shape plus a posture.
     *
     * <p>Feature 178 froze the v1 vocabulary at {@code {name, "", "varies", 1}} — core hardcodes no
     * framework metadata and every declared type derives that shape. {@code EdgeTypeRegistryQueryTest}
     * asserts it for every type in the registry, and {@code EdgeTypeRegistry.Accumulator.merge}
     * CONFLICT-CHECKS description/confidenceClass/version across co-declarers (specializing
     * {@code has_risk}, which properties/spring-security/struts-xml also declare, threw straight out of
     * {@code RetrievalRuntimeFactory}'s constructor and took down the production runtime).
     *
     * <p>So feature 321 adds a POSTURE and nothing else. Posture is merged (OPEN-wins), not
     * conflict-checked, which is exactly what makes it the one field a plugin may add here without
     * either breaking the freeze or speaking for another plugin's extractor.
     */
    private static EdgeTypeDeclaration frozen(String name, NegativeClaimPosture posture) {
        return new EdgeTypeDeclaration(name, "", "varies", 1, false, posture);
    }

    /**
     * Feature 272: the structural-attribute declarations for every Java artifact kind (contract
     * {@code plugin-sdk-structural-attribute.md}). Class-like kinds share a five-attribute set; method/
     * constructor add the signature attributes (method ALSO {@code returnType}); record adds
     * {@code parameterTypes}; field carries the non-signature set.
     */
    private static List<StructuralAttribute> structuralAttributes() {
        List<StructuralAttribute> attributes = new ArrayList<>();
        for (String kind : List.of("java.class", "java.interface", "java.enum", "java.record", "java.annotation")) {
            attributes.add(new StructuralAttribute(kind, "name", Cardinality.SINGLE, MatchStyle.GLOB));
            attributes.add(new StructuralAttribute(kind, JavaArtifactFields.PACKAGE_NAME,
                    Cardinality.SINGLE, MatchStyle.GLOB));
            attributes.add(new StructuralAttribute(kind, JavaArtifactFields.ANNOTATIONS,
                    Cardinality.MULTI, MatchStyle.GLOB));
            attributes.add(new StructuralAttribute(kind, JavaArtifactFields.MODIFIERS,
                    Cardinality.MULTI, MatchStyle.EXACT));
            attributes.add(new StructuralAttribute(kind, JavaArtifactFields.VISIBILITY,
                    Cardinality.SINGLE, MatchStyle.EXACT));
        }
        // java.record carries its canonical-constructor signature too.
        attributes.add(new StructuralAttribute("java.record", JavaArtifactFields.PARAMETER_TYPES,
                Cardinality.MULTI, MatchStyle.GLOB));
        // java.method / java.constructor: signature-bearing.
        for (String kind : List.of("java.method", "java.constructor")) {
            attributes.add(new StructuralAttribute(kind, JavaArtifactFields.CONTAINING_TYPE,
                    Cardinality.SINGLE, MatchStyle.GLOB));
            attributes.add(new StructuralAttribute(kind, JavaArtifactFields.PARAMETER_TYPES,
                    Cardinality.MULTI, MatchStyle.GLOB));
            attributes.add(new StructuralAttribute(kind, JavaArtifactFields.THROWS_TYPES,
                    Cardinality.MULTI, MatchStyle.GLOB));
            attributes.add(new StructuralAttribute(kind, JavaArtifactFields.ANNOTATIONS,
                    Cardinality.MULTI, MatchStyle.GLOB));
            attributes.add(new StructuralAttribute(kind, JavaArtifactFields.MODIFIERS,
                    Cardinality.MULTI, MatchStyle.EXACT));
            attributes.add(new StructuralAttribute(kind, JavaArtifactFields.VISIBILITY,
                    Cardinality.SINGLE, MatchStyle.EXACT));
        }
        // returnType is method-only (a constructor has none).
        attributes.add(new StructuralAttribute("java.method", JavaArtifactFields.RETURN_TYPE,
                Cardinality.SINGLE, MatchStyle.GLOB));
        // java.field.
        attributes.add(new StructuralAttribute("java.field", JavaArtifactFields.CONTAINING_TYPE,
                Cardinality.SINGLE, MatchStyle.GLOB));
        attributes.add(new StructuralAttribute("java.field", JavaArtifactFields.ANNOTATIONS,
                Cardinality.MULTI, MatchStyle.GLOB));
        attributes.add(new StructuralAttribute("java.field", JavaArtifactFields.MODIFIERS,
                Cardinality.MULTI, MatchStyle.EXACT));
        attributes.add(new StructuralAttribute("java.field", JavaArtifactFields.VISIBILITY,
                Cardinality.SINGLE, MatchStyle.EXACT));
        // Feature 298 (FR-005/FR-013): substring glob on the scrubbed initializer (quoted literals need *term*).
        attributes.add(new StructuralAttribute("java.field", JavaArtifactFields.VALUE,
                Cardinality.SINGLE, MatchStyle.GLOB));
        return List.copyOf(attributes);
    }

    private final JavaSourceArtifactExtractor artifactExtractor = new JavaSourceArtifactExtractor();
    private final JavaCallLinkExtractor linkExtractor = new JavaCallLinkExtractor();
    /** Feature 490/492: on unless pluginSettings.java-source.referencesType is off (on by default since 492). */
    private final JavaTypeReferenceLinkExtractor typeReferenceLinkExtractor = new JavaTypeReferenceLinkExtractor();
    private final JavaDeclaresLinkExtractor declaresLinkExtractor = new JavaDeclaresLinkExtractor();
    private final JavaMigrationRiskLinkExtractor migrationRiskLinkExtractor = new JavaMigrationRiskLinkExtractor();
    // Feature 273 (CG1): the additive inheritance extractor (extends/implements/overrides).
    private final JavaInheritanceLinkExtractor inheritanceLinkExtractor = new JavaInheritanceLinkExtractor();
    // Feature 348 (ROADMAP #185): the usage channel. Reads stored declared-type fields only, so it
    // re-parses nothing and never looks at a call site.
    private final JavaExternalBoundaryLinkExtractor externalBoundaryLinkExtractor =
            new JavaExternalBoundaryLinkExtractor();
    private final JavaArchitecturalRoleClassifier roleClassifier = new JavaArchitecturalRoleClassifier();

    @Override
    public PluginDescriptor descriptor() {
        return DESCRIPTOR;
    }

    @Override
    public List<ArtifactExtractor> artifactExtractors() {
        return List.of((projectRoot, context) -> {
            // Feature 241 (T018): route parsing through the shared per-run ParseService (resolved level
            // + single-parse cache), obtained from the context's ParseRunState.
            // Feature 241 (T037): also build the per-run ASM bytecode enricher (auto-on when compiled
            // roots are present; the enricher self-skips with a diagnostic when none resolve) and feed it
            // to the factory so class artifacts gain ADDITIVE bytecode supertype/interface/annotation
            // facts. The fact index lives once in the shared ParseRunState.
            // Feature 241 (T044/RC-006): register per-code DiagnosticBudgets for the HIGH-CARDINALITY
            // recall/ASM codes BEFORE the enricher emits any, so a monorepo run reports an omitted-count
            // instead of flooding agents. Low-cardinality codes (asm.enabled/skipped, language-level) are
            // not budgeted and fall through emitBudgeted -> emit unchanged.
            context.budgetDiagnostics(RecallMissDetector.CODE, HIGH_CARDINALITY_SAMPLE_LIMIT);
            context.budgetDiagnostics(
                    io.effective.retrieval.javaparse.JavaParseDiagnosticCodes.ASM_STALE,
                    HIGH_CARDINALITY_SAMPLE_LIMIT);
            context.budgetDiagnostics(
                    io.effective.retrieval.javaparse.JavaParseDiagnosticCodes.ASM_ROOT_COLLISION,
                    HIGH_CARDINALITY_SAMPLE_LIMIT);
            // The ASM enricher emits its diagnostics straight to the sink during index build, so the sink
            // must be the budgeted channel too (asm.stale/root-collision come from here).
            io.effective.retrieval.javaparse.spi.EnricherContext enricherContext =
                    new io.effective.retrieval.javaparse.spi.EnricherContext(projectRoot,
                            context.projectProfile(), context.parseRunState(), context::emitBudgeted);
            // Feature 241 (T043/FR-011): the java-parse.enrichers.asm knob drives activation — off fully
            // suppresses bytecode reading (asm.skipped reason=disabled-by-profile), on/auto build the
            // index; explicit bytecodeRoots/dependencyJars override auto-discovery.
            io.effective.retrieval.javaparse.JavaParseSettings parseSettings =
                    io.effective.retrieval.javaparse.JavaParseSettings.from(context.projectProfile(), d -> { });
            io.effective.retrieval.javaparse.enrich.AsmBytecodeEnricher enricher =
                    io.effective.retrieval.javaparse.enrich.AsmBytecodeEnricher.forRun(enricherContext,
                            parseSettings);
            JavaSourceExtractionResult result = artifactExtractor.extractWithDiagnostics(projectRoot,
                    context.projectProfile(), context::accepts,
                    io.effective.retrieval.javaparse.ParseService.forRun(context), enricher);
            result.diagnostics().forEach(context::emitBudgeted);
            context.flushDiagnosticBudgets();
            // Feature 348 (ROADMAP #185): the external-FQN boundary records, minted at the TAIL of the
            // pass from the artifacts it just produced, reading only the seven declared-type fields
            // they already carry. It asks nothing about what is in the project: a record naming
            // something this repository DOES declare is removed once, over the whole union, by the
            // platform's placeholder-shadowing rule. That is what makes an incremental re-index and a
            // full rebuild produce the same graph rather than merely a similar one.
            return ExternalBoundaryArtifactFactory.appendTo(withMigrationRisks(result.artifacts()),
                    ARTIFACT_GENERATION_ID);
        });
    }

    @Override
    public Set<String> reboundArtifactIds(List<Artifact> artifacts, Set<String> priorArtifactIds) {
        // A cached annotation use can rebind after a different source file changes.
        Set<String> existing = artifacts.stream().filter(JavaSourceRetrievalPlugin::isDeprecatedRisk)
                .map(Artifact::id).collect(Collectors.toSet());
        DeprecatedAnnotationScope scope = new DeprecatedAnnotationScope(artifacts);
        return artifacts.stream().filter(JavaSourceRetrievalPlugin::hasDeprecatedSpelling)
                .map(source -> {
                    String riskId = deprecatedRiskId(source.id());
                    boolean expected = scope.isJdkDeprecated(source);
                    return expected != existing.contains(riskId) || (!expected && priorArtifactIds.contains(riskId))
                            ? riskId : null;
                })
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
    }

    private static boolean hasDeprecatedSpelling(Artifact source) {
        return PRODUCER.equals(source.producer()) && source.kind().startsWith("java.")
                && source.fields().get(JavaArtifactFields.ANNOTATIONS) instanceof List<?> annotations
                && (annotations.contains("Deprecated") || annotations.contains(JDK_DEPRECATED));
    }

    private static List<Artifact> withMigrationRisks(List<Artifact> sourceArtifacts) {
        DeprecatedAnnotationScope scope = new DeprecatedAnnotationScope(sourceArtifacts);
        List<Artifact> artifacts = new ArrayList<>(sourceArtifacts.size());
        for (Artifact source : sourceArtifacts) {
            artifacts.add(source);
            if (scope.isJdkDeprecated(source)) {
                artifacts.add(deprecatedRisk(source));
            }
        }
        return artifacts;
    }

    private static boolean isDeprecatedRisk(Artifact artifact) {
        return PRODUCER.equals(artifact.producer()) && MigrationRiskFields.KIND.equals(artifact.kind())
                && MIGRATION_RISK_RULE_KEY.equals(artifact.fields().get(MigrationRiskFields.RULE_KEY));
    }

    private static final class DeprecatedAnnotationScope {
        private final List<Artifact> customAnnotations;
        private final Map<String, String> importsByFile = new HashMap<>();
        private final Map<String, List<Artifact>> localTypes;
        private final TypeResolver typeResolver;

        DeprecatedAnnotationScope(List<Artifact> artifacts) {
            customAnnotations = artifacts.stream()
                    .filter(source -> PRODUCER.equals(source.producer())
                            && "java.annotation".equals(source.kind()) && "Deprecated".equals(source.name()))
                    .toList();
            if (customAnnotations.stream().allMatch(JavaTypeScope::isTopLevel)) {
                localTypes = Map.of();
                typeResolver = null;
            } else {
                List<Artifact> types = artifacts.stream().filter(source -> PRODUCER.equals(source.producer())
                        && JavaCallProjectIndex.isTypeKind(source.kind())).toList();
                localTypes = types.stream().filter(DeprecatedAnnotationScope::isLocal)
                        .collect(Collectors.groupingBy(Artifact::qualifiedName));
                typeResolver = new TypeResolver(JavaCallProjectIndex.from(
                        types.stream().filter(type -> !isLocal(type)).toList()));
            }
            for (Artifact source : artifacts) {
                if (PRODUCER.equals(source.producer())
                        && source.fields().get(JavaArtifactFields.IMPORTS) instanceof Map<?, ?> imports) {
                    String explicitImport = deprecatedImport(source, imports);
                    if (explicitImport != null) {
                        importsByFile.put(source.sourceLocation(), explicitImport);
                    }
                }
            }
        }

        private boolean isJdkDeprecated(Artifact source) {
            if (!hasDeprecatedSpelling(source)) {
                return false;
            }
            if (((List<?>) source.fields().get(JavaArtifactFields.ANNOTATIONS)).contains(JDK_DEPRECATED)) {
                return true;
            }

            String scope = JavaCallProjectIndex.containingTypeOf(source)
                    .orElseGet(() -> JavaTypeScope.enclosingFqn(source));
            if (typeResolver != null && hasVisibleMemberAnnotation(source, scope)) {
                return false;
            }
            String explicitImport = importsByFile.get(source.sourceLocation());
            if (explicitImport != null) {
                return JDK_DEPRECATED.equals(explicitImport);
            }
            return customAnnotations.stream().noneMatch(custom -> JavaTypeScope.isTopLevel(custom)
                    && samePackageScope(source, custom));
        }

        private boolean hasVisibleMemberAnnotation(Artifact source, String scope) {
            for (Artifact custom : customAnnotations) {
                String enclosing = JavaTypeScope.enclosingFqn(custom);
                if (!enclosing.isEmpty() && Objects.equals(source.sourceLocation(), custom.sourceLocation())
                        && (scope.equals(enclosing) || scope.startsWith(enclosing + "."))
                        && (!isLocal(custom) || localTypes.getOrDefault(enclosing, List.of()).stream()
                                .anyMatch(owner -> contains(owner, custom) && contains(owner, source)))) {
                    return true;
                }
            }
            // Inherited member types are in scope in the bodies of enclosing types as well.
            for (Artifact owner = scopeOwner(source, scope); owner != null;
                    owner = scopeOwner(source, JavaTypeScope.enclosingFqn(owner))) {
                if (hasInheritedAnnotation(owner, annotation -> true)) {
                    return true;
                }
            }
            return false;
        }

        private boolean hasInheritedAnnotation(Artifact owner, Predicate<Artifact> visible) {
            Deque<Ancestor> ancestors = new ArrayDeque<>();
            Set<Ancestor> visited = new HashSet<>();
            enqueueParents(new Ancestor(owner, true), ancestors);
            while (!ancestors.isEmpty()) {
                Ancestor parent = ancestors.removeFirst();
                if (!visited.add(parent)) {
                    continue;
                }
                Artifact member = declaredDeprecated(parent.type());
                if (member == null) {
                    enqueueParents(parent, ancestors);
                } else if ("java.annotation".equals(member.kind())
                        && inheritedFrom(parent, member) && visible.test(member)) {
                    return true;
                }
                // A declaration hides older members on this branch, even if it is not inherited.
            }
            return false;
        }

        private void enqueueParents(Ancestor descendant, Deque<Ancestor> ancestors) {
            Artifact type = descendant.type();
            if (type.fields().get(JavaArtifactFields.SUPERCLASS) instanceof String parent && !parent.isBlank()) {
                enqueueParent(descendant, parent, ancestors);
            }
            if (type.fields().get(JavaArtifactFields.INTERFACES) instanceof List<?> interfaces) {
                for (Object parent : interfaces) {
                    if (parent instanceof String name) {
                        enqueueParent(descendant, name, ancestors);
                    }
                }
            }
        }

        private void enqueueParent(Ancestor descendant, String name, Deque<Ancestor> ancestors) {
            Artifact parent = scopedSupertype(descendant.type(), name);
            if (parent == null) {
                TypeResolver.Resolution resolved = typeResolver.resolve(descendant.type(), name);
                if (resolved == null) {
                    return;
                }
                parent = resolved.target();
            }
            boolean packageVisible = descendant.packageVisible() && samePackageScope(descendant.type(), parent);
            ancestors.addLast(new Ancestor(parent, packageVisible));
        }

        private boolean inheritedFrom(Ancestor parent, Artifact custom) {
            Object visibility = custom.fields().get(JavaArtifactFields.VISIBILITY);
            return isPublicMember(custom) || "protected".equals(visibility)
                    || (!"private".equals(visibility) && parent.packageVisible());
        }

        private static boolean isLocal(Artifact artifact) {
            return Boolean.TRUE.equals(artifact.fields().get(JavaArtifactFields.LOCAL_TYPE));
        }

        private Artifact scopeOwner(Artifact declaration, String qualifiedName) {
            if (isLocal(declaration)) {
                for (Artifact candidate : localTypes.getOrDefault(qualifiedName, List.of())) {
                    if (contains(candidate, declaration)) {
                        return candidate;
                    }
                }
            }
            return typeResolver.type(qualifiedName);
        }

        private Artifact scopedSupertype(Artifact source, String name) {
            if (source.fields().get(JavaArtifactFields.LOCAL_SUPERTYPES) instanceof Map<?, ?> parents
                    && parents.get(name) instanceof List<?> identity && identity.size() == 2
                    && identity.getFirst() instanceof String qualifiedName && identity.getLast() instanceof Number start) {
                return localTypes.getOrDefault(qualifiedName, List.of()).stream()
                        .filter(parent -> Objects.equals(source.sourceLocation(), parent.sourceLocation())
                                && parent.fields().get(JavaArtifactFields.LOCAL_RANGE) instanceof List<?> range
                                && range.getFirst() instanceof Number position && position.longValue() == start.longValue())
                        .findFirst().orElse(null);
            }
            return null;
        }

        private static boolean contains(Artifact owner, Artifact declaration) {
            return Objects.equals(owner.sourceLocation(), declaration.sourceLocation())
                    && owner.fields().get(JavaArtifactFields.LOCAL_RANGE) instanceof List<?> scope
                    && declaration.fields().get(JavaArtifactFields.LOCAL_RANGE) instanceof List<?> location
                    && ((Number) scope.getFirst()).longValue() <= ((Number) location.getFirst()).longValue()
                    && ((Number) scope.getLast()).longValue() >= ((Number) location.getLast()).longValue();
        }

        private Artifact declaredDeprecated(Artifact owner) {
            String qualifiedName = owner.qualifiedName() + ".Deprecated";
            if (isLocal(owner)) {
                return localTypes.getOrDefault(qualifiedName, List.of()).stream()
                        .filter(member -> contains(owner, member)).findFirst().orElse(null);
            }
            Artifact member = typeResolver.type(qualifiedName);
            return member != null && Objects.equals(owner.sourceLocation(), member.sourceLocation()) ? member : null;
        }

        private boolean isPublicMember(Artifact member) {
            if ("public".equals(member.fields().get(JavaArtifactFields.VISIBILITY))) {
                return true;
            }
            Artifact owner = scopeOwner(member, JavaTypeScope.enclosingFqn(member));
            return owner != null && ("java.interface".equals(owner.kind()) || "java.annotation".equals(owner.kind()));
        }

        private static boolean samePackageScope(Artifact source, Artifact custom) {
            return JavaTypeScope.packageField(source).equals(JavaTypeScope.packageField(custom))
                    && source.module().equals(custom.module())
                    && (Boolean.TRUE.equals(source.fields().get(JavaArtifactFields.TEST_SCOPE))
                            || !Boolean.TRUE.equals(custom.fields().get(JavaArtifactFields.TEST_SCOPE)));
        }

        private String deprecatedImport(Artifact source, Map<?, ?> imports) {
            for (String kind : List.of("normal", "static")) {
                if (imports.get(kind) instanceof List<?> names) {
                    for (Object name : names) {
                        if (name instanceof String qualified && qualified.endsWith(".Deprecated")
                                && ("normal".equals(kind) || importsAnnotationType(source, qualified))) {
                            return qualified;
                        }
                    }
                }
            }
            return null;
        }

        private boolean importsAnnotationType(Artifact source, String qualified) {
            if (typeResolver == null) {
                return false;
            }
            Predicate<Artifact> visible = annotation -> isPublicMember(annotation)
                    || (!"private".equals(annotation.fields().get(JavaArtifactFields.VISIBILITY))
                            && samePackageScope(source, annotation));
            Artifact owner = typeResolver.type(qualified.substring(0, qualified.lastIndexOf('.')));
            if (owner == null) {
                return false;
            }
            Artifact member = declaredDeprecated(owner);
            return member == null ? hasInheritedAnnotation(owner, visible)
                    : "java.annotation".equals(member.kind()) && visible.test(member);
        }

        private record Ancestor(Artifact type, boolean packageVisible) {}
    }

    private static Artifact deprecatedRisk(Artifact source) {
        String id = deprecatedRiskId(source.id());
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put(MigrationRiskFields.CATEGORY, MigrationRiskFields.CATEGORY_DEPRECATED_API);
        fields.put(MigrationRiskFields.SEVERITY, MigrationRiskFields.SEVERITY_MEDIUM);
        fields.put(MigrationRiskFields.TITLE, "Deprecated Java declaration migration risk");
        fields.put(MigrationRiskFields.SOURCE_ARTIFACT_ID, source.id());
        fields.put(MigrationRiskFields.RULE_KEY, MIGRATION_RISK_RULE_KEY);
        fields.put(MigrationRiskFields.DETAIL, "JDK @Deprecated declaration");
        Evidence sourceEvidence = source.evidence().getFirst();
        // Feature 338: both endpoints are the declaration's parser range, carried over from the source
        // artifact's own evidence.
        Evidence evidence = new Evidence(PRODUCER, source.sourceLocation(), sourceEvidence.lineStart(),
                sourceEvidence.lineEnd(), source.name(), "Java declaration annotated @Deprecated", Confidence.EXACT,
                EvidencePrecision.EXACT_RANGE);
        return new Artifact(id, MigrationRiskFields.KIND, source.module(),
                MigrationRiskFields.CATEGORY_DEPRECATED_API,
                source.id() + ":" + MIGRATION_RISK_RULE_KEY,
                "Migration risk for deprecated Java declaration " + source.qualifiedName(),
                "migration risk Java Deprecated DEPRECATED_API " + source.qualifiedName() + " " + source.id(),
                source.sourceLocation(), fields, PRODUCER, ARTIFACT_GENERATION_ID, List.of(evidence));
    }

    private static String deprecatedRiskId(String sourceId) {
        return ArtifactIds.migrationRisk(MigrationRiskFields.CATEGORY_DEPRECATED_API,
                sourceId, MIGRATION_RISK_RULE_KEY);
    }

    @Override
    public List<LinkExtractor> linkExtractors() {
        return List.of(linkExtractor, typeReferenceLinkExtractor, declaresLinkExtractor, migrationRiskLinkExtractor,
                inheritanceLinkExtractor, externalBoundaryLinkExtractor);
    }

    /**
     * Feature 490 (research R7): the effective {@code referencesType} value, which a changed built-in default
     * would otherwise leave out of the index's profile-input hash. Empty when off, so an index built without the
     * link keeps the exact pre-490 hash. Feature 492 (research R6): the value names the link's source granularity, so
     * an index 490 built with member sources no longer matches and is rebuilt.
     */
    @Override
    public String indexInputFingerprint(io.effective.retrieval.core.api.model.ProjectProfile profile) {
        return JavaSourceSettings.from(profile, diagnostic -> { }).referencesType()
                ? "referencesType=on;sources=type" : "";
    }

    @Override
    public List<RoleClassifier> roleClassifiers() {
        return List.of(roleClassifier);
    }

    /**
     * Feature 163 (FR-002): the plugin-supplied resolution-key deriver. Mints the SAME opaque keys
     * {@link JavaCallResolver} captures per file, so core can derive a change set's affected keys from
     * cached∪fresh artifacts without re-parsing (key parity, RISK-3).
     */
    @Override
    public java.util.Optional<io.effective.retrieval.core.api.plugin.ResolutionKeyDeriver> resolutionKeyDeriver() {
        return java.util.Optional.of(JavaResolutionKeys::keysAffectedBy);
    }

    /**
     * Feature 337 (FR-001) — this plugin's single structural-plausibility rule: a project holding at
     * least 1,000 {@code java.method} artifacts and ZERO {@code calls} links has almost certainly lost
     * its call graph rather than genuinely having none.
     *
     * <p>Both names are OURS. {@code java.method} is declared in {@link #descriptor()}'s kind list above
     * and {@code calls} is {@link JavaCallEvidenceFactory#LINK_TYPE}; core evaluates the triple without
     * knowing what either means (Principle I). Declaring it here rather than in core-runtime is the whole
     * point of the SDK hook.
     *
     * <p><strong>Why 1,000.</strong> The shape this exists to catch is the measured
     * {@code alfresco-community-repo} wipe: 119,176 links surviving with 0 {@code calls} while the method
     * count stayed in the thousands. The threshold trades a real miss for zero false alarms — a genuine
     * project below 1,000 methods with no call edges is rare but possible (interface-only or
     * generated-model modules), and a false "your index is broken" on a healthy small corpus would be
     * worse than the miss. That miss is stated, not hidden (spec SC-006).
     *
     * <p>Both legs are required. 1,000 methods WITH one call edge is clean, and 999 methods with zero
     * calls is clean; neither leg alone can fire this.
     */
    @Override
    public List<io.effective.retrieval.core.api.model.StructuralPlausibilityRule> structuralPlausibilityRules() {
        return List.of(new io.effective.retrieval.core.api.model.StructuralPlausibilityRule(
                "java.method", 1000, JavaCallEvidenceFactory.LINK_TYPE));
    }

    /**
     * Feature 499 (FR-006): {@code external.java.type} is a cross-file aggregate. The boundary factory
     * emits one contribution per (FQN, referencing file) whose non-evidence content is a function of the
     * FQN alone, and the platform assembles them into one record, so the record survives every
     * single-file incremental edit exactly.
     */
    @Override
    public Set<String> crossFileAggregateKinds() {
        return Set.of(JavaExternalBoundaryFields.KIND);
    }
}
