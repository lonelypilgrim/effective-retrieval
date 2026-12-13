package io.effective.retrieval.core.runtime.validate;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.plugin.LinkFacetFields;
import io.effective.retrieval.core.runtime.validate.SeverityMatrix.Domains;
import io.effective.retrieval.graph.snapshot.DefaultWalkPolicy;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * Feature 151 — the PURE {@code validate_refactoring} composition root. Given a subject artifact id + a
 * planned {@link ChangeType} (+ optional {@code newName}/{@code newSignature}/{@code newPath}), it projects
 * already-persisted typed links into a bounded, evidence-backed {@link ValidationResult} of contract-breakage
 * {@link Finding}s, each banded by the FR-006 {@link SeverityMatrix}. NEW composition root (per-subjectKind
 * dispatch), NOT a {@code FixContextReadModel} extension (I2).
 *
 * <p><b>No I/O, no state, deterministic</b> (FR-016): identical snapshot ⇒ {@code equals} result regardless
 * of artifact/link insertion order (findings sorted by {@link Finding#ORDER}; advisory lists sorted).
 *
 * <p><b>Bounded read path</b> (O2): reads via {@link GraphSnapshot#artifact}/{@link GraphSnapshot#linksTo}/
 * {@link GraphSnapshot#linksFrom}/{@link GraphSnapshot#exists} ONLY; {@link GraphSnapshot#linksUnboundedScan()}
 * is NEVER called (audited by a throwing double). Per-domain count caps + a shared content-size packer
 * byte trim keep a 433-caller subject from flooding (FR-008).
 *
 * <p><b>Plugin-first</b> (FR-001): references registered namespaced kind/link/domain STRINGS only; imports NO
 * {@code io.effective.retrieval.plugin.*} package.
 */
public final class ValidateRefactoringReadModel {

    // ===== Hard caps (constitution VI / gate-3 O-1: reuse FixContextReadModel MAX_* = 50) =====
    public static final int MAX_FINDINGS_PER_DOMAIN = 50;
    public static final int RESPONSE_SIZE_CEILING = 262144;
    // CG2 (Feature 274): the polymorphic caller-union depth cap (mirrors the traverse default depth = 8).
    private static final int POLYMORPHIC_UNION_MAX_DEPTH = 8;


    // ===== Registered namespaced link-type STRINGS (plugin-first; no plugin import) =====
    static final String LINK_INJECTS = "injects";
    static final String LINK_CONFIGURED_AS = "configured_as";
    static final String LINK_WEB_HANDLED_BY = "web.handled_by";
    static final String LINK_SPRING_ENDPOINT_HANDLED_BY = "spring.endpoint.handled_by";
    static final String LINK_TESTS = "tests";
    static final String LINK_CALLS = "calls";
    static final String LINK_DECLARES = "declares";
    static final String LINK_MAPS_TO = "maps_to";
    static final String LINK_CHANGESET_CREATES_TABLE = "changeset.creates_table";
    static final String LINK_CONFIGURES = "configures";
    static final String LINK_SAME_METHOD_AS = "same_method_as";                     // junit sibling join
    static final String LINK_IMPLEMENTS_STATEMENT = "class.implements_statement";   // mybatis.mapper
    static final String LINK_BACKS_ACTION = "bean.backs_action";                    // struts.action
    // Feature 493 (FR-001, research R12): the java.type-reference inputs. A type-reference link is identified by
    // the core-owned sites facet (LinkFacetFields), never by its plugin's link type; extends/implements carry the
    // supertype clauses such links omit.
    static final String LINK_EXTENDS = "extends";
    static final String LINK_IMPLEMENTS = "implements";
    static final String ADVISORY_TYPE_REFERENCE_NESTED = "java.type-reference.nested-types";
    static final String ADVISORY_TYPE_REFERENCE_ABSENT = "java.type-reference.not-present-in-index";

    static final String CONFIDENCE_EXACT = "EXACT";
    static final String CONFIDENCE_MANUAL = "MANUAL";

    // CG3 (Feature 275, C1/D3): the `calls` link-field VALUE that gates the java.caller REVIEW→BREAKING
    // promotion. Mirrors the producer's CallSiteRetargeter.BYTECODE_CONFIRMED marker; a plain STRING here so
    // core-runtime imports NO plugin type (Plugin-first, FR-001). Read from `resolutionStrategy`/`targetPrecision`.
    static final String BYTECODE_CONFIRMED = "bytecode-confirmed";

    /** The always-advisory honesty surface (FR-010): never findings, never affect overall. */
    static final List<String> ADVISORY_UNCHECKED = List.of(
            "reflection",
            "spring.default-bean-naming",
            "template.property-refs",
            "freemarker.template-refs",
            "jsp",
            "wiring.by-type-vs-by-name",
            "java.field-references");

    /**
     * Compose the bounded validation result for {@code subjectId} + {@code changeType}. Never throws on
     * degenerate inputs.
     *
     * @param snapshot        the active snapshot; null/empty → not-indexed envelope
     * @param subjectId       the subject artifact id; null/blank/unknown → not-indexed envelope; unsupported kind →
     *                        unsupported-kind envelope
     * @param changeType      the resolved change type (the service parses the wire token; null → service emits
     *                        unsupported_change_type before reaching here)
     * @param newName         optional rename target (rename collision probe)
     * @param newSignature    optional signature-change target (overload collision probe)
     * @param newPath         optional move target (FQN-change detection)
     * @param includeInferred when false, INFERRED/HEURISTIC findings (calls/class-level tests/configures) drop
     */
    public ValidationResult validate(GraphSnapshot snapshot, String subjectId, ChangeType changeType,
                                     String newName, String newSignature, String newPath,
                                     boolean includeInferred) {
        // Feature 235 (FR-003/FR-003b): only a truly unbound index (snapshot == null) is not_indexed (191 I-A).
        if (snapshot == null) {
            return notIndexed();
        }
        // A present index (incl. loaded-but-empty: artifactCount() == 0) with an unresolved subject id —
        // null/blank or simply not in the graph — is "subject not found in a present index", NOT not_indexed.
        if (subjectId == null || subjectId.isBlank()) {
            return subjectNotFound();
        }
        Optional<Artifact> resolved = snapshot.artifact(subjectId);
        if (resolved.isEmpty()) {
            return subjectNotFound();
        }
        if (changeType == null) {
            return unsupportedChangeType();
        }
        Artifact subjectArtifact = resolved.get();
        String kind = subjectArtifact.kind();
        if (!isSupportedKind(kind)) {
            return unsupportedKind();
        }
        // signature-change is method-only; move is type/entity-only (FR-002, Q6; 500 FR-001).
        if (changeType == ChangeType.SIGNATURE_CHANGE && !SeverityMatrix.KIND_METHOD.equals(kind)) {
            return unsupportedChangeType();
        }
        if (changeType == ChangeType.MOVE
                && !(SeverityMatrix.isTypeKind(kind) || SeverityMatrix.KIND_ENTITY.equals(kind))) {
            return unsupportedChangeType();
        }

        ValidationResult.Subject subject = subject(snapshot, subjectArtifact);
        String gen = snapshot.graphGenerationId();
        String artifactGen = snapshot.artifactGenerationId();

        // Move semantics (FR-012): same-FQN move = SAFE-with-note; pkg-change move = rename row.
        String moveNote = null;
        boolean sameFqnMove = false;
        if (changeType == ChangeType.MOVE) {
            Boolean fqnChanges = movePackageChangesFqn(subjectId, newPath);
            if (Boolean.FALSE.equals(fqnChanges)) {
                sameFqnMove = true;
                moveNote = "same-FQN move breaks nothing the graph tracks (links are by id/FQN, not path).";
            } else if (fqnChanges == null) {
                moveNote = "move without newPath: the FQN-change could not be determined; "
                        + "listing the rename-row dependents.";
            }
        }

        List<Finding> findings = new ArrayList<>();
        TotalCounters totals = new TotalCounters();
        Set<String> presentFrameworkDomains = new LinkedHashSet<>();
        if (!sameFqnMove) {
            collectFindings(snapshot, subjectArtifact, subjectId, kind, changeType, includeInferred,
                    findings, totals, presentFrameworkDomains);
        }
        // Collision probe (FR-007): rename/signature-change with a supplied new id that already exists.
        collisionFinding(snapshot, subjectArtifact, subjectId, kind, changeType, newName, newSignature)
                .ifPresent(findings::add);

        // Feature 493 (R4): the type-reference advisories ride only where that domain was evaluated.
        boolean typeReferenceEvaluated = !sameFqnMove
                && SeverityMatrix.isTypeKind(kind);
        List<String> uncheckedDomains = uncheckedDomains(presentFrameworkDomains, typeReferenceEvaluated,
                snapshot.holdsLinkField(LinkFacetFields.SITES));
        return assemble(subject, changeType, findings, totals, uncheckedDomains, moveNote, artifactGen, gen);
    }

    private static boolean isSupportedKind(String kind) {
        return SeverityMatrix.isTypeKind(kind)
                || SeverityMatrix.KIND_METHOD.equals(kind)
                || SeverityMatrix.KIND_BEAN.equals(kind) || SeverityMatrix.KIND_ENTITY.equals(kind)
                || SeverityMatrix.KIND_TABLE.equals(kind);
    }

    // ===== per-subjectKind dispatch =====

    private void collectFindings(GraphSnapshot snapshot, Artifact subject, String subjectId, String kind,
                                 ChangeType change, boolean includeInferred, List<Finding> out,
                                 TotalCounters totals, Set<String> presentFrameworkDomains) {
        switch (kind) {
            // Feature 266 (FR-009/FR-012a): java.interface mirrors java.class — TYPE-LEVEL incoming-dependency
            // findings only, via the SAME classFindings handler. No recursion into the interface's methods.
            // Feature 500 (FR-001): enum, record and annotation types take the same type-level handler.
            case SeverityMatrix.KIND_CLASS, SeverityMatrix.KIND_INTERFACE, SeverityMatrix.KIND_ENUM,
                    SeverityMatrix.KIND_RECORD, SeverityMatrix.KIND_ANNOTATION ->
                    classFindings(snapshot, subjectId, change, includeInferred,
                    out, totals, presentFrameworkDomains);
            case SeverityMatrix.KIND_METHOD -> methodFindings(snapshot, subjectId, change, includeInferred,
                    out, totals);
            case SeverityMatrix.KIND_BEAN -> beanFindings(snapshot, subjectId, change, out, totals,
                    presentFrameworkDomains);
            case SeverityMatrix.KIND_ENTITY -> entityFindings(snapshot, subjectId, change, out, totals);
            case SeverityMatrix.KIND_TABLE -> tableFindings(snapshot, subjectId, change, out, totals);
            default -> { /* unreachable: guarded by isSupportedKind */ }
        }
    }

    // java.class: configured_as→bean→incoming injects; factory-method 2-hop; web.handled_by; tests; calls
    // (incl. ctor, class-targeted); maps_to (if entity backing); configures (config.ref).
    private void classFindings(GraphSnapshot snapshot, String classId, ChangeType change,
                               boolean includeInferred, List<Finding> out, TotalCounters totals,
                               Set<String> presentFrameworkDomains) {
        // configured_as: bean→class (incoming). Each bean is a bean-config dependent + a 1-hop to injects.
        List<Finding> injection = new ArrayList<>();
        List<Finding> beanConfig = new ArrayList<>();
        for (Link configuredAs : typed(snapshot.linksTo(classId), LINK_CONFIGURED_AS)) {
            String beanId = configuredAs.sourceId();
            addFinding(beanConfig, snapshot, classId, change, Domains.SPRING_BEAN_CONFIG, beanId,
                    LINK_CONFIGURED_AS, configuredAs, List.of());
            for (Link injects : typed(snapshot.linksTo(beanId), LINK_INJECTS)) {
                addFinding(injection, snapshot, classId, change, Domains.SPRING_INJECTION,
                        injects.sourceId(), LINK_INJECTS, injects,
                        List.of(LINK_CONFIGURED_AS + ":" + beanId));
            }
        }
        // factory-method beans (I3): declares→method→incoming configured_as.
        for (Link declares : typed(snapshot.linksFrom(classId), LINK_DECLARES)) {
            String memberId = declares.targetId();
            for (Link configuredAs : typed(snapshot.linksTo(memberId), LINK_CONFIGURED_AS)) {
                addFinding(beanConfig, snapshot, classId, change, Domains.SPRING_BEAN_CONFIG,
                        configuredAs.sourceId(), LINK_CONFIGURED_AS, configuredAs,
                        List.of(LINK_DECLARES + ":" + memberId));
            }
        }
        capInto(out, totals, Domains.SPRING_INJECTION, injection);
        capInto(out, totals, Domains.SPRING_BEAN_CONFIG, beanConfig);

        // web.handled_by: servlet→class (incoming).
        List<Finding> web = new ArrayList<>();
        for (Link link : typed(snapshot.linksTo(classId), LINK_WEB_HANDLED_BY)) {
            addFinding(web, snapshot, classId, change, Domains.WEB_SERVLET, link.sourceId(),
                    LINK_WEB_HANDLED_BY, link, List.of());
        }
        capInto(out, totals, Domains.WEB_SERVLET, web);

        // tests: test→class (incoming), HEURISTIC — REVIEW; inferred-gated.
        if (includeInferred) {
            List<Finding> tests = new ArrayList<>();
            for (Link link : typed(snapshot.linksTo(classId), LINK_TESTS)) {
                addFinding(tests, snapshot, classId, change, Domains.JUNIT_CALLER, link.sourceId(),
                        LINK_TESTS, link, List.of());
            }
            capInto(out, totals, Domains.JUNIT_CALLER, tests);
        }

        // calls: caller→class (incoming, incl. ctor + class-targeted), INFERRED/HEURISTIC — REVIEW.
        if (includeInferred) {
            capInto(out, totals, Domains.JAVA_CALLER, callerFindings(snapshot, classId, change));
        }

        // maps_to: this class might be an entity backing — outgoing maps_to (rare for java.class, but evaluated).
        List<Finding> mapping = new ArrayList<>();
        for (Link link : typed(snapshot.linksFrom(classId), LINK_MAPS_TO)) {
            addFinding(mapping, snapshot, classId, change, Domains.JPA_MAPPING, link.targetId(),
                    LINK_MAPS_TO, link, List.of());
        }
        capInto(out, totals, Domains.JPA_MAPPING, mapping);

        // configures: config.property→class (incoming, INFERRED) — config.ref REVIEW, inferred-gated.
        if (includeInferred) {
            List<Finding> configRef = new ArrayList<>();
            for (Link link : typed(snapshot.linksTo(classId), LINK_CONFIGURES)) {
                addFinding(configRef, snapshot, classId, change, Domains.CONFIG_REF, link.sourceId(),
                        LINK_CONFIGURES, link, List.of());
            }
            capInto(out, totals, Domains.CONFIG_REF, configRef);
        }

        // Fixture-gated framework domain (absent in openmrs-core): mybatis class.implements_statement
        // (class→statement, outgoing). FreeMarker template references are NOT a checkable java.class contract:
        // the graph carries NO template→class edge (struts emits renders_template action→template; freemarker
        // emits template.referenced_by template→action — neither targets a java.class). FreeMarker is therefore
        // an always-advisory uncheckedDomain (freemarker.template-refs), never a finding (151 gate-4 #1).
        List<Finding> mybatis = new ArrayList<>();
        for (Link link : typed(snapshot.linksFrom(classId), LINK_IMPLEMENTS_STATEMENT)) {
            addFinding(mybatis, snapshot, classId, change, Domains.MYBATIS_MAPPER, link.targetId(),
                    LINK_IMPLEMENTS_STATEMENT, link, List.of());
        }
        if (!mybatis.isEmpty()) {
            presentFrameworkDomains.add(Domains.MYBATIS_MAPPER);
        }
        capInto(out, totals, Domains.MYBATIS_MAPPER, mybatis);

        // Feature 493 (FR-001-FR-004): types that name this one. Evaluated whatever includeInferred says; that
        // flag only drops the sources whose chosen link is not EXACT/MANUAL. Last, so an earlier domain's
        // overflow handle is unchanged unless this domain overflows too.
        capInto(out, totals, Domains.JAVA_TYPE_REFERENCE,
                typeReferenceFindings(snapshot, classId, change, includeInferred));
    }

    /**
     * Feature 493 (R2, R12): one finding per dependent of {@code typeId}, over its incoming type-reference links
     * (a non-empty {@code sites} facet, not {@code defaultWalk: exclude}), {@code extends} and {@code implements}
     * links. Per source the link is chosen by
     * confidence first, so an EXACT link is never hidden behind an INFERRED one, then by type, then by id.
     */
    private List<Finding> typeReferenceFindings(GraphSnapshot snapshot, String typeId, ChangeType change,
                                                boolean includeInferred) {
        Map<String, Link> chosen = new TreeMap<>();
        String ownTree = topLevelName(snapshot, snapshot.artifact(typeId).map(Artifact::qualifiedName).orElse(null));
        for (Link link : snapshot.linksTo(typeId)) {
            if (isTypeReferenceInput(link) && !typeId.equals(link.sourceId())
                    && !inOwnTree(snapshot, link.sourceId(), ownTree)) {
                chosen.merge(link.sourceId(), link, (a, b) -> TYPE_REFERENCE_CHOICE.compare(a, b) <= 0 ? a : b);
            }
        }
        List<Finding> findings = new ArrayList<>();
        for (Link link : chosen.values()) {
            if (includeInferred || Finding.confidenceRank(link.confidence().name()) == 0) {
                addFinding(findings, snapshot, typeId, change, Domains.JAVA_TYPE_REFERENCE, link.sourceId(),
                        link.type(), link, List.of());
            }
        }
        return findings;
    }

    private static final java.util.Comparator<Link> TYPE_REFERENCE_CHOICE =
            java.util.Comparator.<Link>comparingInt(l -> Finding.confidenceRank(l.confidence().name()))
                    .thenComparingInt(l -> typeReferenceTypeRank(l.type()))
                    .thenComparing(Link::id);

    /**
     * Feature 493 (spec edge case "self and own tree", diff gate r1): a reference from inside the subject's own
     * top-level tree is never a dependent. A type-reference producer may already drop it (java-source does); an
     * {@code extends}/{@code implements} link does not (e.g. {@code class Node { static class Leaf extends Node {} }}),
     * and both types move and rename together in one file.
     */
    private static boolean inOwnTree(GraphSnapshot snapshot, String sourceId, String ownTree) {
        if (ownTree == null) {
            return false;
        }
        String qualifiedName = snapshot.artifact(sourceId).map(Artifact::qualifiedName).orElse(null);
        return qualifiedName != null && (qualifiedName.equals(ownTree) || qualifiedName.startsWith(ownTree + "."));
    }

    /** The top-level type enclosing {@code qualifiedName}: walk up while the parent name is a type artifact. */
    private static String topLevelName(GraphSnapshot snapshot, String qualifiedName) {
        if (qualifiedName == null || qualifiedName.isBlank()) {
            return null;
        }
        String top = qualifiedName;
        for (int dot = top.lastIndexOf('.'); dot > 0; dot = top.lastIndexOf('.')) {
            String parent = top.substring(0, dot);
            if (!isTypeName(snapshot, parent)) {
                break;
            }
            top = parent;
        }
        return top;
    }

    private static boolean isTypeName(GraphSnapshot snapshot, String qualifiedName) {
        for (String kind : SeverityMatrix.TYPE_KINDS) {
            if (snapshot.exists(kind + ":" + qualifiedName)) {
                return true;
            }
        }
        return false;
    }

    private static int typeReferenceTypeRank(String type) {
        return switch (type) {
            case LINK_EXTENDS -> 0;
            case LINK_IMPLEMENTS -> 1;
            default -> 2;
        };
    }

    /**
     * Research R12: a supertype link, or a type-reference link (a non-empty {@code sites} facet) that is not marked
     * {@code defaultWalk: exclude} (an import-only reference). The exclusion is decided here, as a fact about the
     * link, not as a walk: {@code DefaultWalkPolicy.counts} is for walkers.
     */
    private static boolean isTypeReferenceInput(Link link) {
        String type = link.type();
        if (LINK_EXTENDS.equals(type) || LINK_IMPLEMENTS.equals(type)) {
            return true;
        }
        return DefaultWalkPolicy.hasSites(link)
                && !LinkFacetFields.DEFAULT_WALK_EXCLUDE.equals(link.fields().get(LinkFacetFields.DEFAULT_WALK));
    }

    // java.method: incoming calls (incl. ctor) REVIEW; method-level tests + same_method_as BREAKING; incoming
    // spring.endpoint.handled_by BREAKING; incoming configured_as (factory-method target) BREAKING.
    private void methodFindings(GraphSnapshot snapshot, String methodId, ChangeType change,
                                boolean includeInferred, List<Finding> out, TotalCounters totals) {
        // configured_as method-target: bean→method (incoming).
        List<Finding> beanConfig = new ArrayList<>();
        for (Link link : typed(snapshot.linksTo(methodId), LINK_CONFIGURED_AS)) {
            addFinding(beanConfig, snapshot, methodId, change, Domains.SPRING_BEAN_CONFIG, link.sourceId(),
                    LINK_CONFIGURED_AS, link, List.of());
        }
        capInto(out, totals, Domains.SPRING_BEAN_CONFIG, beanConfig);

        // spring.endpoint.handled_by: endpoint→method (incoming).
        List<Finding> endpoints = new ArrayList<>();
        for (Link link : typed(snapshot.linksTo(methodId), LINK_SPRING_ENDPOINT_HANDLED_BY)) {
            addFinding(endpoints, snapshot, methodId, change, Domains.SPRING_ENDPOINT, link.sourceId(),
                    LINK_SPRING_ENDPOINT_HANDLED_BY, link, List.of());
        }
        capInto(out, totals, Domains.SPRING_ENDPOINT, endpoints);

        // tests: test→method (incoming). Method-level tests are an EXACT/by-name contract → BREAKING per matrix.
        // Also recover sibling tests via same_method_as (FR-013): a test bound to a sibling method-id that the
        // junit join maps to this method (test --same_method_as--> method).
        List<Finding> tests = new ArrayList<>();
        java.util.Set<String> seenTests = new LinkedHashSet<>();
        for (Link link : typed(snapshot.linksTo(methodId), LINK_TESTS)) {
            if (seenTests.add(link.sourceId())) {
                addFinding(tests, snapshot, methodId, change, Domains.JUNIT_CALLER, link.sourceId(),
                        LINK_TESTS, link, List.of());
            }
        }
        for (Link sibling : typed(snapshot.linksTo(methodId), LINK_SAME_METHOD_AS)) {
            if (seenTests.add(sibling.sourceId())) {
                addFinding(tests, snapshot, methodId, change, Domains.JUNIT_CALLER, sibling.sourceId(),
                        LINK_SAME_METHOD_AS, sibling, List.of(LINK_SAME_METHOD_AS + ":" + methodId));
            }
        }
        capInto(out, totals, Domains.JUNIT_CALLER, tests);

        // calls: caller→method (incoming), INFERRED/HEURISTIC — REVIEW, inferred-gated.
        if (includeInferred) {
            capInto(out, totals, Domains.JAVA_CALLER, callerFindings(snapshot, methodId, change));
        }
    }

    // spring.bean: incoming injects (bean-id contract, BREAKING); configured_as backing-class (REVIEW on rename).
    private void beanFindings(GraphSnapshot snapshot, String beanId, ChangeType change, List<Finding> out,
                              TotalCounters totals, Set<String> presentFrameworkDomains) {
        List<Finding> injection = new ArrayList<>();
        for (Link link : typed(snapshot.linksTo(beanId), LINK_INJECTS)) {
            addFinding(injection, snapshot, beanId, change, Domains.SPRING_INJECTION, link.sourceId(),
                    LINK_INJECTS, link, List.of());
        }
        capInto(out, totals, Domains.SPRING_INJECTION, injection);

        // configured_as: bean→class (outgoing from the bean) — the backing class.
        List<Finding> beanConfig = new ArrayList<>();
        for (Link link : typed(snapshot.linksFrom(beanId), LINK_CONFIGURED_AS)) {
            addFinding(beanConfig, snapshot, beanId, change, Domains.SPRING_BEAN_CONFIG, link.targetId(),
                    LINK_CONFIGURED_AS, link, List.of());
        }
        capInto(out, totals, Domains.SPRING_BEAN_CONFIG, beanConfig);

        // Struts bean.backs_action: action→bean (incoming), fixture-gated.
        List<Finding> struts = new ArrayList<>();
        for (Link link : typed(snapshot.linksTo(beanId), LINK_BACKS_ACTION)) {
            addFinding(struts, snapshot, beanId, change, Domains.STRUTS_ACTION, link.sourceId(),
                    LINK_BACKS_ACTION, link, List.of());
        }
        if (!struts.isEmpty()) {
            presentFrameworkDomains.add(Domains.STRUTS_ACTION);
        }
        capInto(out, totals, Domains.STRUTS_ACTION, struts);
    }

    // jpa.entity: outgoing maps_to db.table (delete=B, rename=R per I-B matrix).
    private void entityFindings(GraphSnapshot snapshot, String entityId, ChangeType change, List<Finding> out,
                                TotalCounters totals) {
        List<Finding> mapping = new ArrayList<>();
        for (Link link : typed(snapshot.linksFrom(entityId), LINK_MAPS_TO)) {
            addFinding(mapping, snapshot, entityId, change, Domains.JPA_MAPPING, link.targetId(),
                    LINK_MAPS_TO, link, List.of());
        }
        capInto(out, totals, Domains.JPA_MAPPING, mapping);
    }

    // db.table: incoming maps_to (entity) + incoming changeset.creates_table (liquibase) — both BREAKING (C1).
    private void tableFindings(GraphSnapshot snapshot, String tableId, ChangeType change, List<Finding> out,
                               TotalCounters totals) {
        List<Finding> mapping = new ArrayList<>();
        for (Link link : typed(snapshot.linksTo(tableId), LINK_MAPS_TO)) {
            addFinding(mapping, snapshot, tableId, change, Domains.JPA_MAPPING, link.sourceId(),
                    LINK_MAPS_TO, link, List.of());
        }
        capInto(out, totals, Domains.JPA_MAPPING, mapping);

        List<Finding> liquibase = new ArrayList<>();
        for (Link link : typed(snapshot.linksTo(tableId), LINK_CHANGESET_CREATES_TABLE)) {
            addFinding(liquibase, snapshot, tableId, change, Domains.LIQUIBASE, link.sourceId(),
                    LINK_CHANGESET_CREATES_TABLE, link, List.of());
        }
        capInto(out, totals, Domains.LIQUIBASE, liquibase);
    }

    private List<Finding> callerFindings(GraphSnapshot snapshot, String subjectId, ChangeType change) {
        List<Finding> callers = new ArrayList<>();
        Set<String> directCallerIds = new LinkedHashSet<>();
        for (Link link : typed(snapshot.linksTo(subjectId), LINK_CALLS)) {
            directCallerIds.add(link.sourceId());
            addFinding(callers, snapshot, subjectId, change, Domains.JAVA_CALLER, link.sourceId(),
                    LINK_CALLS, link, List.of());
        }
        // CG2 (Feature 274, FR-007/D1): consume the polymorphic caller union so validate_refactoring's
        // blast radius covers callers reached through the `overrides` hierarchy (the override-method
        // callers the plain `calls` reverse walk misses), in parity with `impact`. The union honors the
        // link-type scope (FR-011): a {calls}-scoped consumer adds nothing. Direct callers already emitted
        // above are NOT duplicated (the direct path is authoritative, FR-010).
        addPolymorphicCallerFindings(callers, snapshot, subjectId, change, directCallerIds);
        return callers;
    }

    /**
     * CG2 (Feature 274): append findings for the polymorphic (override-reached) callers the union surfaces
     * that are NOT already direct callers. Each carries INFERRED confidence + the `overrides` reach
     * provenance (the immediate `overrides` waypoint id in {@code via}); evidence anchors on the bridging
     * `overrides` link so every finding stays evidence-backed (constitution Principle IV).
     */
    private void addPolymorphicCallerFindings(List<Finding> out, GraphSnapshot snapshot, String subjectId,
            ChangeType change, Set<String> directCallerIds) {
        io.effective.retrieval.graph.snapshot.PolymorphicCallerUnion union =
                new io.effective.retrieval.graph.snapshot.PolymorphicCallerUnion();
        // CG2 (Cursor-diff fold, FR-011 scope note): validate_refactoring has NO link-type-scope or depth
        // knob at its public surface (unlike impact's RetrievalControls) — it is BY CONTRACT always the
        // default depth (8) + unrestricted link-type scope (Set.of()). So its polymorphic caller set cannot
        // be {calls}-narrowed (FR-011 is N/A here — there is no consumer scope to honor), and it always
        // unions, matching impact's DEFAULT-controls behaviour. (A future controls-bearing validate API
        // would thread controls.maxDepth()/allowedLinkTypes() here for non-default parity.)
        io.effective.retrieval.graph.snapshot.PolymorphicCallerUnion.UnionResult result = union.compute(
                snapshot, subjectId,
                io.effective.retrieval.graph.snapshot.PolymorphicCallerUnion.Mode.CALLER_ENUMERATION,
                POLYMORPHIC_UNION_MAX_DEPTH,
                io.effective.retrieval.graph.snapshot.GraphTraversalService.DEFAULT_MAX_VISITED_NODES, // budget
                Set.of());
        for (var member : result.members()) {
            if (directCallerIds.contains(member.artifactId())
                    || !"overrides".equals(member.via())) {
                continue; // direct callers already emitted; only override-reached callers are NEW here
            }
            List<io.effective.retrieval.graph.snapshot.PolymorphicCallerUnion.PathStep> chain =
                    result.callerPaths().get(member.artifactId());
            String overrideWaypoint = chain == null ? "" : immediateOverrideMethod(chain, member.artifactId());
            Link bridge = overridesBridge(snapshot, overrideWaypoint);
            if (bridge == null) {
                continue; // no materialized overrides edge to anchor evidence — skip (zero-dangling)
            }
            addFinding(out, snapshot, subjectId, change, Domains.JAVA_CALLER, member.artifactId(),
                    "overrides", bridge, overrideWaypoint.isBlank() ? List.of() : List.of(overrideWaypoint));
        }
    }

    /** The override METHOD a polymorphic caller calls (the node just before the caller in its union path). */
    private static String immediateOverrideMethod(
            List<io.effective.retrieval.graph.snapshot.PolymorphicCallerUnion.PathStep> chain, String callerId) {
        // chain = [M, ...overrides waypoint(s)..., caller]; the override method the caller calls is the
        // node immediately preceding the caller (the last `calls` hop's source).
        for (int i = chain.size() - 1; i > 0; i--) {
            if (chain.get(i).artifactId().equals(callerId)) {
                return chain.get(i - 1).artifactId();
            }
        }
        return "";
    }

    /** The materialized {@code overrides} edge OUT of {@code overrideMethodId} (for evidence). */
    private static Link overridesBridge(GraphSnapshot snapshot, String overrideMethodId) {
        if (overrideMethodId == null || overrideMethodId.isBlank()) {
            return null;
        }
        for (Link link : snapshot.linksFrom(overrideMethodId)) {
            if ("overrides".equals(link.type())) {
                return link;
            }
        }
        return null;
    }

    // ===== finding builder =====

    private void addFinding(List<Finding> out, GraphSnapshot snapshot, String subjectId, ChangeType change,
                            String domain, String dependentId, String linkType, Link link, List<String> via) {
        Optional<Severity> severity = SeverityMatrix.severity(subjectKindOf(subjectId, snapshot),
                change, domain);
        if (severity.isEmpty()) {
            return; // — cell: not emitted for this subject×change.
        }
        // CG3 (Feature 275, C1/D3/FR-006): the SeverityMatrix is confidence-blind and returns REVIEW for every
        // java.caller cell. Per-link override: a java.caller finding whose underlying `calls` link is the
        // bytecode-confirmed EXACT band (compiler ground truth for the target) escalates REVIEW→BREAKING — the
        // change WILL definitely break that exact call site. The override is gated on the `bytecode-confirmed`
        // provenance MARKER (not the EXACT value alone — defense-in-depth, FR-006), so a stray EXACT `calls`
        // edge lacking the marker stays REVIEW, and heuristic/INFERRED/stale/SS callers never promote. CG2's
        // override-reached (pure-indirect) callers are anchored on the `overrides` bridge link (linkType !=
        // "calls"), so the calls-typed predicate inherently never promotes them.
        // Feature 493 (R3): the same per-link override for a type reference whose chosen link is EXACT (or MANUAL,
        // which the choice and the includeInferred filter rank with EXACT) — the dependent's source names the
        // type, so the change does not compile until it is updated.
        Severity effectiveSeverity = isBytecodeConfirmedCallsPromotion(domain, linkType, link)
                || (Domains.JAVA_TYPE_REFERENCE.equals(domain) && Finding.confidenceRank(link.confidence().name()) == 0)
                ? Severity.BREAKING
                : severity.get();
        String dependentKind = snapshot.artifact(dependentId).map(Artifact::kind).orElse("");
        Finding.Evidence evidence = evidenceFrom(link);
        Finding finding = new Finding(domain, effectiveSeverity, link.confidence().name(), dependentId,
                dependentKind, linkType, via, evidence, note(domain, change), remediation(domain));
        out.add(finding);
    }

    /**
     * CG3 (Feature 275, FR-006): true iff this finding is a {@code java.caller} backed by a {@code calls} link
     * in the compiler-grade band — confidence {@code EXACT} AND the {@code bytecode-confirmed} provenance
     * marker (read from {@code resolutionStrategy}; {@code JavaCallEvidenceFactory} writes the same value to
     * {@code targetPrecision}). The marker is REQUIRED — {@code confidence == EXACT} alone does NOT promote.
     */
    private static boolean isBytecodeConfirmedCallsPromotion(String domain, String linkType, Link link) {
        return Domains.JAVA_CALLER.equals(domain)
                && LINK_CALLS.equals(linkType)
                && LINK_CALLS.equals(link.type())
                && link.confidence() == Confidence.EXACT
                && BYTECODE_CONFIRMED.equals(link.fields().get("resolutionStrategy"))
                // Defense-in-depth: JavaCallEvidenceFactory writes the marker to BOTH carrier fields from the
                // same source value, so a divergence would signal a producer bug — require the pair to agree.
                && BYTECODE_CONFIRMED.equals(link.fields().get("targetPrecision"));
    }

    private static String subjectKindOf(String subjectId, GraphSnapshot snapshot) {
        return snapshot.artifact(subjectId).map(Artifact::kind).orElse("");
    }

    private static Finding.Evidence evidenceFrom(Link link) {
        List<io.effective.retrieval.core.api.model.Evidence> evidence = link.evidence();
        if (evidence == null || evidence.isEmpty()) {
            return null; // recorded in missingEvidence by the assembler.
        }
        io.effective.retrieval.core.api.model.Evidence first = evidence.get(0);
        if (first.sourcePath() == null || first.sourcePath().isBlank()) {
            return null;
        }
        return new Finding.Evidence(first.sourcePath(), first.lineStart(), first.lineEnd());
    }

    // ===== caps + assembly =====

    private static void capInto(List<Finding> out, TotalCounters totals, String domain, List<Finding> domainFindings) {
        domainFindings.sort(Finding.ORDER);
        totals.qualifying += domainFindings.size();
        int keep = Math.min(domainFindings.size(), MAX_FINDINGS_PER_DOMAIN);
        if (domainFindings.size() > MAX_FINDINGS_PER_DOMAIN) {
            totals.omitted += domainFindings.size() - MAX_FINDINGS_PER_DOMAIN;
            totals.truncated = true;
            totals.truncatedSection = domain;
        }
        out.addAll(domainFindings.subList(0, keep));
    }

    private ValidationResult assemble(ValidationResult.Subject subject, ChangeType change, List<Finding> findings,
                                      TotalCounters totals, List<String> uncheckedDomains, String moveNote,
                                      String artifactGen, String graphGen) {
        List<Finding> sorted = new ArrayList<>(findings);
        sorted.sort(Finding.ORDER);

        List<String> missingEvidence = new ArrayList<>();
        for (Finding f : sorted) {
            if (f.evidence() == null) {
                missingEvidence.add(f.dependentId());
            }
        }

        List<Severity> severities = sorted.stream().map(Finding::severity).toList();
        Severity overall = Severity.overall(severities);

        Map<String, Integer> byDomain = new TreeMap<>();
        Map<String, Integer> bySeverity = new TreeMap<>();
        for (Finding f : sorted) {
            byDomain.merge(f.domain(), 1, Integer::sum);
            bySeverity.merge(f.severity().name(), 1, Integer::sum);
        }

        boolean truncated = totals.truncated;
        int omitted = totals.omitted;
        String followup = truncated && totals.truncatedSection != null
                ? totals.truncatedSection + "@after=" + lastIdInDomain(sorted, totals.truncatedSection)
                : null;

        ValidationResult result = new ValidationResult(ValidationResult.STATUS_OK, null, subject, change.wire(),
                overall, List.copyOf(sorted), truncated, omitted, followup,
                Map.copyOf(byDomain), Map.copyOf(bySeverity),
                List.copyOf(uncheckedDomains), List.copyOf(missingEvidence), moveNote, artifactGen, graphGen);
        return new ValidationResponsePacker().pack(result);
    }

    private static String lastIdInDomain(List<Finding> findings, String domain) {
        String last = null;
        for (Finding f : findings) {
            if (domain.equals(f.domain())) {
                last = f.dependentId();
            }
        }
        return last;
    }

    // ===== honesty surface (FR-010) =====

    private List<String> uncheckedDomains(Set<String> presentFrameworkDomains, boolean typeReferenceEvaluated,
                                          boolean typeReferencesHeld) {
        Set<String> domains = new LinkedHashSet<>(ADVISORY_UNCHECKED);
        // Feature 493 (FR-005, FR-006): nested types are never a type-reference finding of their outer type, and
        // an index without type-reference links (no link carries the sites facet) answers from extends/implements
        // alone.
        if (typeReferenceEvaluated) {
            domains.add(ADVISORY_TYPE_REFERENCE_NESTED);
            if (!typeReferencesHeld) {
                domains.add(ADVISORY_TYPE_REFERENCE_ABSENT);
            }
        }
        // A framework domain that produced ≥1 finding for this subject is CHECKED (a finding), not advisory.
        if (!presentFrameworkDomains.contains(Domains.MYBATIS_MAPPER)) {
            domains.add("mybatis.mapper.not-present-in-index");
        }
        if (!presentFrameworkDomains.contains(Domains.STRUTS_ACTION)) {
            domains.add("struts.action.not-present-in-index");
        }
        List<String> ordered = new ArrayList<>(domains);
        ordered.sort(String::compareTo);
        return ordered;
    }

    // ===== move FQN-change detection (FR-012) =====

    /**
     * Returns {@code Boolean.TRUE} if {@code newPath} changes the subject's FQN (package-change move),
     * {@code Boolean.FALSE} if the FQN is unchanged (same-FQN move), or {@code null} if {@code newPath} is
     * absent (FQN-change undetermined). The FQN is the part of the id after the kind prefix, up to the first
     * {@code #} (member sep). For a {@code newPath} that looks like an FQN/id, the simple name is compared.
     */
    static Boolean movePackageChangesFqn(String subjectId, String newPath) {
        if (newPath == null || newPath.isBlank()) {
            return null;
        }
        String currentFqn = fqnOf(subjectId);
        String currentSimple = simpleName(currentFqn);
        String candidateSimple = simpleName(newPath.trim());
        // Same simple name but a different package qualifier → FQN change. A newPath equal to the current FQN
        // (or carrying the same package) → same FQN.
        String candidateFqn = candidateFqnFromPath(newPath.trim(), currentSimple);
        return !currentFqn.equals(candidateFqn);
    }

    private static String candidateFqnFromPath(String newPath, String currentSimple) {
        // Accept either a dotted FQN ("org.new.Pkg.Foo") or a file-ish path ("org/new/pkg/Foo.java").
        String normalized = newPath;
        if (normalized.endsWith(".java")) {
            normalized = normalized.substring(0, normalized.length() - ".java".length());
        }
        normalized = normalized.replace('/', '.');
        return normalized;
    }

    private static String fqnOf(String id) {
        int colon = id.indexOf(':');
        String afterKind = colon >= 0 ? id.substring(colon + 1) : id;
        int hash = afterKind.indexOf('#');
        return hash >= 0 ? afterKind.substring(0, hash) : afterKind;
    }

    private static String simpleName(String fqn) {
        int dot = fqn.lastIndexOf('.');
        return dot >= 0 ? fqn.substring(dot + 1) : fqn;
    }

    // ===== collision probe (FR-007) =====

    private Optional<Finding> collisionFinding(GraphSnapshot snapshot, Artifact subject, String subjectId,
                                               String kind, ChangeType change, String newName,
                                               String newSignature) {
        String candidateId = candidateId(subjectId, kind, change, newName, newSignature);
        if (candidateId == null || candidateId.equals(subjectId)) {
            return Optional.empty(); // no-op self-rename or no new id supplied → no collision probe.
        }
        if (!snapshot.exists(candidateId)) {
            return Optional.empty();
        }
        String subtype = change == ChangeType.SIGNATURE_CHANGE ? "overloadCollision" : "nameCollision";
        String dependentKind = snapshot.artifact(candidateId).map(Artifact::kind).orElse(kind);
        String note = "collision: the candidate id already exists in the index. This is an EXACT-string id "
                + "match, NOT a JLS-erasure-aware overload check (a generic-vs-raw mismatch could miss a JLS "
                + "clash). subtype=" + subtype;
        Finding.Evidence evidence = subject.evidence().isEmpty() ? null
                : new Finding.Evidence(subject.evidence().get(0).sourcePath(),
                        subject.evidence().get(0).lineStart(), subject.evidence().get(0).lineEnd());
        return Optional.of(new Finding(Domains.COLLISION, Severity.BREAKING,
                snapshot.artifact(candidateId).flatMap(a -> a.evidence().stream().findFirst())
                        .map(e -> e.confidence().name()).orElse(CONFIDENCE_EXACT),
                candidateId, dependentKind, "exists", List.of(), evidence, note,
                "choose a different " + (change == ChangeType.SIGNATURE_CHANGE ? "signature" : "name")
                        + "; the candidate id is already taken."));
    }

    /** Build the candidate new id from newName (rename/class/entity) or newSignature (method, I-D grammar). */
    static String candidateId(String subjectId, String kind, ChangeType change, String newName,
                              String newSignature) {
        if (change == ChangeType.SIGNATURE_CHANGE) {
            if (newSignature == null || newSignature.isBlank()) {
                return null;
            }
            String declaringFqcn = declaringFqcn(subjectId);
            return SeverityMatrix.KIND_METHOD + ":" + declaringFqcn + "#" + newSignature.trim();
        }
        if (change == ChangeType.RENAME) {
            if (newName == null || newName.isBlank()) {
                return null;
            }
            return renameCandidateId(subjectId, kind, newName.trim());
        }
        return null;
    }

    private static String declaringFqcn(String methodId) {
        String fqn = fqnOf(methodId); // afterKind up to '#'
        // For a method id "java.method:org.openmrs.Allergies#add(Allergy)", fqnOf returns the declaring FQCN.
        return fqn;
    }

    private static String renameCandidateId(String subjectId, String kind, String newName) {
        int colon = subjectId.indexOf(':');
        String afterKind = colon >= 0 ? subjectId.substring(colon + 1) : subjectId;
        int hash = afterKind.indexOf('#');
        // A member id (java.method): a rename renames the METHOD-NAME segment, keeping the declaring FQCN and
        // the parameter list verbatim (gate-4 #2). e.g. java.method:org.x.Allergies#add(Allergy) + remove →
        // java.method:org.x.Allergies#remove(Allergy). A newName carrying its own '(' is taken verbatim as the
        // full new signature.
        if (hash >= 0) {
            String typePart = afterKind.substring(0, hash);
            String memberPart = afterKind.substring(hash + 1); // e.g. "add(Allergy)"
            String renamedMember;
            if (newName.contains("(")) {
                renamedMember = newName;
            } else {
                int paren = memberPart.indexOf('(');
                String paramSuffix = paren >= 0 ? memberPart.substring(paren) : "";
                renamedMember = newName + paramSuffix;
            }
            return kind + ":" + typePart + "#" + renamedMember;
        }
        // A type/entity id: replace the simple name (last dotted segment) with newName (which may itself be a
        // full FQN or a simple name).
        if (newName.contains(".") || newName.contains(":")) {
            String simple = newName.contains(":") ? newName.substring(newName.indexOf(':') + 1) : newName;
            return kind + ":" + simple;
        }
        int dot = afterKind.lastIndexOf('.');
        String renamedType = dot >= 0 ? afterKind.substring(0, dot + 1) + newName : newName;
        return kind + ":" + renamedType;
    }

    // ===== notes + remediation (FR-005/FR-006 per-cell reasoning) =====

    private static String note(String domain, ChangeType change) {
        return switch (domain) {
            case Domains.SPRING_INJECTION -> change == ChangeType.RENAME
                    ? "a rename breaks an FQN/by-name binding, but a by-TYPE-wired Spring bean may survive a "
                            + "rename; the graph cannot distinguish by-name vs by-type wiring (REVIEW)."
                    : "the injected dependency is removed; every injector breaks.";
            case Domains.SPRING_BEAN_CONFIG -> "the bean definition references this artifact "
                    + "(class/factory-method); the change breaks the bean wiring.";
            case Domains.WEB_SERVLET -> "web.handled_by binds to the FQN string; rename/delete breaks the "
                    + "web.xml <servlet-class> contract.";
            case Domains.SPRING_ENDPOINT -> "the @RequestMapping/endpoint binds to this method; the change "
                    + "breaks the endpoint handler contract.";
            case Domains.JUNIT_CALLER -> "a covering test references this artifact; the change may break the "
                    + "test (HEURISTIC at class level).";
            case Domains.JAVA_CALLER -> "a bytecode-confirmed (compiler-grade EXACT) caller is auto-BREAKING — "
                    + "the change definitely breaks that exact call site; an INFERRED/HEURISTIC caller stays "
                    + "REVIEW (the graph cannot be certain the call resolves to this method).";
            case Domains.JPA_MAPPING -> change == ChangeType.RENAME
                    ? "the table is unchanged; the ORM mapping breaks only if the entity name is derived (REVIEW)."
                    : "the entity/table mapping target moves or vanishes.";
            case Domains.LIQUIBASE -> "the Liquibase create-table DDL names this table; rename/delete breaks "
                    + "the create/reference contract.";
            case Domains.CONFIG_REF -> "configures is an INFERRED config.property→class name-match heuristic; "
                    + "surfaced as REVIEW, never BREAKING.";
            case Domains.MYBATIS_MAPPER -> "a MyBatis mapper statement binds to this class FQN; the change "
                    + "breaks the mapper interface contract.";
            case Domains.STRUTS_ACTION -> "a Struts action is backed by this bean; the change breaks the "
                    + "action→bean wiring.";
            case Domains.JAVA_TYPE_REFERENCE -> "the dependent names this type in its source (an import, a "
                    + "qualified name, a simple name or a supertype clause); the change does not compile until "
                    + "that reference is updated.";
            default -> "";
        };
    }

    private static String remediation(String domain) {
        return switch (domain) {
            case Domains.SPRING_INJECTION -> "update the ref=/bean id in the Spring config.";
            case Domains.SPRING_BEAN_CONFIG -> "update the class=/factory-method in the bean definition.";
            case Domains.WEB_SERVLET -> "update the <servlet-class> in web.xml.";
            case Domains.SPRING_ENDPOINT -> "update the @RequestMapping handler reference.";
            case Domains.JUNIT_CALLER -> "update the referencing test.";
            case Domains.JAVA_CALLER -> "update the calling site.";
            case Domains.JPA_MAPPING -> "update the <class>/entity mapping in the ORM file.";
            case Domains.LIQUIBASE -> "update the create-table/changeset in the Liquibase changelog.";
            case Domains.CONFIG_REF -> "review the config.property reference.";
            case Domains.MYBATIS_MAPPER -> "update the MyBatis mapper namespace/type reference.";
            case Domains.STRUTS_ACTION -> "update the Struts action bean reference.";
            case Domains.JAVA_TYPE_REFERENCE -> "update the dependent's reference to the type (import, qualified "
                    + "name or supertype clause) in the same change.";
            default -> "review the dependent.";
        };
    }

    // ===== subject ref + helpers =====

    private static ValidationResult.Subject subject(GraphSnapshot snapshot, Artifact artifact) {
        String containingTypeId = declaringTypeId(snapshot, artifact.id());
        io.effective.retrieval.core.api.model.Evidence first = artifact.evidence().get(0);
        return new ValidationResult.Subject(artifact.id(), nullSafe(artifact.name()),
                nullSafe(artifact.qualifiedName()), artifact.kind(), containingTypeId,
                first.sourcePath(), first.lineStart(), first.lineEnd(), first.confidence().name());
    }

    private static String declaringTypeId(GraphSnapshot snapshot, String memberId) {
        for (Link link : snapshot.linksTo(memberId)) {
            if (LINK_DECLARES.equals(link.type())) {
                return link.sourceId();
            }
        }
        return null;
    }

    private static Iterable<Link> typed(Iterable<Link> links, String type) {
        List<Link> out = new ArrayList<>();
        for (Link link : links) {
            if (type.equals(link.type())) {
                out.add(link);
            }
        }
        return out;
    }

    private static String nullSafe(String value) {
        return value == null ? "" : value;
    }

    // ===== envelopes =====

    private static ValidationResult notIndexed() {
        return envelope(ValidationResult.STATUS_NOT_INDEXED, ValidationResult.NOT_INDEXED_HINT);
    }

    /** Feature 235 (FR-003b): present index, unresolved subject id (incl. loaded-but-empty) — not not_indexed. */
    private static ValidationResult subjectNotFound() {
        return envelope(ValidationResult.STATUS_SUBJECT_NOT_FOUND, ValidationResult.SUBJECT_NOT_FOUND_HINT);
    }

    private static ValidationResult unsupportedKind() {
        return envelope(ValidationResult.STATUS_UNSUPPORTED_KIND, ValidationResult.UNSUPPORTED_KIND_HINT);
    }

    private static ValidationResult unsupportedChangeType() {
        return envelope(ValidationResult.STATUS_UNSUPPORTED_CHANGE_TYPE,
                ValidationResult.UNSUPPORTED_CHANGE_TYPE_HINT);
    }

    private static ValidationResult envelope(String status, String hint) {
        return new ValidationResult(status, hint, null, null, null, List.of(), false, 0, null,
                Map.of(), Map.of(), List.of(), List.of(), null, null, null);
    }

    /** Per-domain running totals used to compute truncation/omittedCount across capped domains. */
    private static final class TotalCounters {
        int qualifying;
        int omitted;
        boolean truncated;
        String truncatedSection;
    }
}
