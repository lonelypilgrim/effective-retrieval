package io.effective.retrieval.core.runtime.index;

import io.effective.retrieval.core.api.model.ArchitecturalRole;
import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Diagnostic;
import io.effective.retrieval.core.api.model.DiagnosticSeverity;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.model.RoleClassificationDiagnosticCodes;
import io.effective.retrieval.core.api.plugin.ParseRunState;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.plugin.RoleClassificationContext;
import io.effective.retrieval.core.api.plugin.RoleClassificationResult;
import io.effective.retrieval.core.api.plugin.RoleClassifier;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

public class RoleAssignmentService {
    static final String PRODUCER = "role-assignment";
    private static final int SAMPLE_LIMIT = 5;
    private static final String UNKNOWN_ACTION = "Inspect whether the producer plugin has an applicable role classifier or the record lacks enough metadata.";
    private static final String INVALID_ACTION = "Fix the classifier to emit a declared valid role.* value or return no positive role when metadata is insufficient.";
    private static final String AMBIGUOUS_ACTION = "Narrow the producing plugin's classifiers so exactly one positive role is emitted for the record.";
    private static final String FAILED_ACTION = "Inspect the classifier failure and rerun indexing after the plugin fix; unaffected records continue indexing.";

    public Result assign(
            ProjectProfile profile,
            String generationId,
            List<RetrievalPlugin> plugins,
            List<Artifact> artifacts,
            List<Link> links
    ) {
        return assign(profile, generationId, plugins, artifacts, links, null);
    }

    /**
     * Feature 347 (FR-016): the overload that releases transient run state first.
     *
     * <p>Link extraction is over by the time role assignment runs, so the parse cache and the
     * bytecode fact index are dead weight — but they were still live while this method copied every
     * artifact and every link, which is a second peak on top of the largest one. Releasing here,
     * rather than at the end of the run, is the whole point of the placement.
     *
     * <p>Core does not name a single slot: {@link ParseRunState#releaseTransient()} drops whatever
     * the parse seam declared transient when it created it. A {@code null} run state (every existing
     * caller, and the tests) is simply nothing to release.
     */
    public Result assign(
            ProjectProfile profile,
            String generationId,
            List<RetrievalPlugin> plugins,
            List<Artifact> artifacts,
            List<Link> links,
            ParseRunState parseRunState
    ) {
        // Validate BEFORE releasing. The release is irreversible — it drops the parse cache and the
        // bytecode fact index — so doing it ahead of the argument checks meant a call that was going
        // to be rejected still destroyed the run's state on its way to throwing.
        Objects.requireNonNull(profile, "profile");
        String generation = require(generationId, "generationId");
        if (parseRunState != null) {
            parseRunState.releaseTransient();
        }
        Map<String, RetrievalPlugin> pluginsById = pluginsById(plugins);
        List<ForeignClassifier> foreignClassifiers = foreignClassifiers(plugins);
        Map<String, Artifact> artifactsById = (artifacts == null ? List.<Artifact>of() : artifacts).stream()
                .collect(Collectors.toMap(Artifact::id, artifact -> artifact, (left, right) -> left, LinkedHashMap::new));
        List<Diagnostic> diagnostics = new ArrayList<>();
        Map<String, List<Diagnostic>> diagnosticsByProducer = new LinkedHashMap<>();
        Map<UnknownKey, UnknownBucket> unknowns = new TreeMap<>();

        List<Artifact> enrichedArtifacts = (artifacts == null ? List.<Artifact>of() : artifacts).stream()
                .map(artifact -> assignArtifact(profile, generation, pluginsById, foreignClassifiers, artifact,
                        diagnostics, diagnosticsByProducer, unknowns))
                .toList();
        List<Link> enrichedLinks = (links == null ? List.<Link>of() : links).stream()
                .map(link -> assignLink(profile, generation, pluginsById, foreignClassifiers, artifactsById, link,
                        diagnostics, diagnosticsByProducer, unknowns))
                .toList();

        // Feature 499 (D4, FR-012): role assignment runs over the RAW union, where a declared cross-file
        // aggregate is still one contribution per file; its id is counted and sampled once.
        Set<String> aggregateKinds = CrossFileAggregateAssembly.aggregateKinds(plugins == null ? List.of() : plugins);
        for (UnknownBucket bucket : unknowns.values()) {
            Diagnostic diagnostic = unknownDiagnostic(bucket,
                    RoleClassificationContext.ARTIFACT.equals(bucket.key().recordKind())
                            && aggregateKinds.contains(bucket.key().category()), generation);
            diagnostics.add(diagnostic);
            diagnosticsByProducer.computeIfAbsent(bucket.key().producer(), ignored -> new ArrayList<>()).add(diagnostic);
        }

        return new Result(enrichedArtifacts, enrichedLinks, diagnostics, diagnosticsByProducer);
    }

    private Artifact assignArtifact(
            ProjectProfile profile,
            String generationId,
            Map<String, RetrievalPlugin> pluginsById,
            List<ForeignClassifier> foreignClassifiers,
            Artifact artifact,
            List<Diagnostic> diagnostics,
            Map<String, List<Diagnostic>> diagnosticsByProducer,
            Map<UnknownKey, UnknownBucket> unknowns
    ) {
        RoleClassificationContext context = RoleClassificationContext.forArtifact(profile, artifact, generationId);
        Assignment assignment = assignRecord(profile, generationId, pluginsById, artifact.producer(),
                context, RecordInfo.artifact(artifact), diagnostics, diagnosticsByProducer, unknowns,
                foreignClassifiers);
        Map<String, Object> fields = fieldsWithRole(artifact.fields(), assignment);
        return new Artifact(artifact.id(), artifact.kind(), artifact.module(), artifact.name(), artifact.qualifiedName(),
                artifact.summary(), artifact.searchableText(), artifact.sourceLocation(), fields, artifact.producer(),
                artifact.generationId(), artifact.evidence());
    }

    private Link assignLink(
            ProjectProfile profile,
            String generationId,
            Map<String, RetrievalPlugin> pluginsById,
            List<ForeignClassifier> foreignClassifiers,
            Map<String, Artifact> artifactsById,
            Link link,
            List<Diagnostic> diagnostics,
            Map<String, List<Diagnostic>> diagnosticsByProducer,
            Map<UnknownKey, UnknownBucket> unknowns
    ) {
        RoleClassificationContext context = RoleClassificationContext.forLink(profile, link,
                artifactsById.get(link.sourceId()), artifactsById.get(link.targetId()), generationId);
        Assignment assignment = assignRecord(profile, generationId, pluginsById, link.producer(), context,
                RecordInfo.link(link), diagnostics, diagnosticsByProducer, unknowns, foreignClassifiers);
        Map<String, Object> fields = fieldsWithRole(link.fields(), assignment);
        return new Link(link.id(), link.sourceId(), link.targetId(), link.type(), link.confidence(), link.reason(),
                fields, link.producer(), link.generationId(), link.evidence());
    }

    private Assignment assignRecord(
            ProjectProfile profile,
            String generationId,
            Map<String, RetrievalPlugin> pluginsById,
            String producer,
            RoleClassificationContext context,
            RecordInfo record,
            List<Diagnostic> diagnostics,
            Map<String, List<Diagnostic>> diagnosticsByProducer,
            Map<UnknownKey, UnknownBucket> unknowns,
            List<ForeignClassifier> foreignClassifiers
    ) {
        RetrievalPlugin plugin = pluginsById.get(producer);
        List<RoleClassifier> classifiers = plugin == null ? List.of() : plugin.roleClassifiers();

        List<PositiveRole> positives = new ArrayList<>();
        for (RoleClassifier classifier : classifiers) {
            Set<String> supportedRoles;
            try {
                supportedRoles = supportedRoles(classifier);
            } catch (RuntimeException ex) {
                Diagnostic diagnostic = invalidDiagnostic(record, producer, safeClassifierId(classifier), null,
                        generationId);
                diagnostics.add(diagnostic);
                addProducerDiagnostic(diagnosticsByProducer, producer, diagnostic);
                return Assignment.unknown();
            }

            RoleClassificationResult result;
            try {
                result = classifier.classify(context);
            } catch (RuntimeException ex) {
                Diagnostic diagnostic = failedDiagnostic(record, producer, safeClassifierId(classifier), ex,
                        generationId);
                diagnostics.add(diagnostic);
                addProducerDiagnostic(diagnosticsByProducer, producer, diagnostic);
                return Assignment.unknown();
            }

            if (result == null) {
                Diagnostic diagnostic = invalidDiagnostic(record, producer, safeClassifierId(classifier), null,
                        generationId);
                diagnostics.add(diagnostic);
                addProducerDiagnostic(diagnosticsByProducer, producer, diagnostic);
                return Assignment.unknown();
            }
            if (result.role() == null) {
                continue;
            }

            String role;
            try {
                role = ArchitecturalRole.requireValid(result.role(), "role");
            } catch (RuntimeException ex) {
                Diagnostic diagnostic = invalidDiagnostic(record, producer, result.classifierId(), result.role(),
                        generationId);
                diagnostics.add(diagnostic);
                addProducerDiagnostic(diagnosticsByProducer, producer, diagnostic);
                return Assignment.unknown();
            }
            if (!ArchitecturalRole.isCommon(role) && !supportedRoles.contains(role)) {
                Diagnostic diagnostic = invalidDiagnostic(record, producer, result.classifierId(), role, generationId);
                diagnostics.add(diagnostic);
                addProducerDiagnostic(diagnosticsByProducer, producer, diagnostic);
                return Assignment.unknown();
            }
            positives.add(new PositiveRole(role, result.classifierId(), result.reason()));
        }

        Map<String, PositiveRole> distinct = new LinkedHashMap<>();
        for (PositiveRole positive : positives) {
            distinct.putIfAbsent(positive.role(), positive);
        }
        // Intra-producer ambiguity is unchanged: >1 distinct producer role → AMBIGUOUS → unknown.
        if (distinct.size() > 1) {
            Diagnostic diagnostic = ambiguousDiagnostic(record, producer, positives, generationId);
            diagnostics.add(diagnostic);
            addProducerDiagnostic(diagnosticsByProducer, producer, diagnostic);
            return Assignment.unknown();
        }

        // Feature 116: consult FOREIGN classifiers (other plugins opting into foreign artifacts), then
        // resolve the producer positive (if any) + foreign positives by a deterministic role precedence.
        // Foreign classifiers are best-effort enrichers: a throwing/invalid foreign result is ignored
        // (it never corrupts the producing plugin's diagnostics).
        List<PositiveRole> foreignPositives = foreignPositives(foreignClassifiers, producer, context);
        for (PositiveRole foreign : foreignPositives) {
            distinct.putIfAbsent(foreign.role(), foreign);
        }
        if (distinct.isEmpty()) {
            addUnknown(unknowns, producer, record);
            return Assignment.unknown();
        }
        PositiveRole winner = distinct.values().stream()
                .min(Comparator.comparingInt((PositiveRole p) -> ArchitecturalRole.precedence(p.role()))
                        .thenComparing(PositiveRole::role))
                .orElseThrow();
        return new Assignment(winner.role(), winner.classifierId(), winner.reason());
    }

    /**
     * Run every FOREIGN classifier (a classifier whose plugin opted into foreign artifacts AND is not
     * the record's producer) and collect their valid positive roles. Best-effort: skips throwing,
     * null, invalid, or undeclared-role foreign results without emitting producer diagnostics.
     */
    private List<PositiveRole> foreignPositives(List<ForeignClassifier> foreignClassifiers, String producer,
            RoleClassificationContext context) {
        List<PositiveRole> positives = new ArrayList<>();
        for (ForeignClassifier foreign : foreignClassifiers) {
            if (foreign.pluginId().equals(producer)) {
                continue; // already ran as the producer's own classifier
            }
            RoleClassificationResult result;
            try {
                result = foreign.classifier().classify(context);
            } catch (RuntimeException ex) {
                continue;
            }
            if (result == null || result.role() == null) {
                continue;
            }
            String role;
            try {
                role = ArchitecturalRole.requireValid(result.role(), "role");
            } catch (RuntimeException ex) {
                continue;
            }
            Set<String> supported;
            try {
                supported = supportedRoles(foreign.classifier());
            } catch (RuntimeException ex) {
                continue;
            }
            if (!ArchitecturalRole.isCommon(role) && !supported.contains(role)) {
                continue;
            }
            positives.add(new PositiveRole(role, result.classifierId(), result.reason()));
        }
        return positives;
    }

    private List<ForeignClassifier> foreignClassifiers(List<RetrievalPlugin> plugins) {
        List<ForeignClassifier> result = new ArrayList<>();
        for (RetrievalPlugin plugin : plugins == null ? List.<RetrievalPlugin>of() : plugins) {
            if (plugin == null || plugin.descriptor() == null) {
                continue;
            }
            String pluginId = plugin.descriptor().id();
            for (RoleClassifier classifier : plugin.roleClassifiers() == null
                    ? List.<RoleClassifier>of() : plugin.roleClassifiers()) {
                boolean foreign;
                try {
                    foreign = classifier.appliesToForeignArtifacts();
                } catch (RuntimeException ex) {
                    foreign = false;
                }
                if (foreign) {
                    result.add(new ForeignClassifier(pluginId, classifier));
                }
            }
        }
        return result;
    }

    private Set<String> supportedRoles(RoleClassifier classifier) {
        Set<String> roles = new LinkedHashSet<>();
        for (String role : classifier.supportedRoles() == null ? List.<String>of() : classifier.supportedRoles()) {
            roles.add(ArchitecturalRole.requireValid(role, "supported role"));
        }
        return roles;
    }

    private Map<String, Object> fieldsWithRole(Map<String, Object> existing, Assignment assignment) {
        Map<String, Object> fields = new LinkedHashMap<>(existing == null ? Map.of() : existing);
        fields.remove(ArchitecturalRole.CLASSIFIER_FIELD);
        fields.remove(ArchitecturalRole.REASON_FIELD);
        fields.put(ArchitecturalRole.FIELD, assignment.role());
        if (!ArchitecturalRole.UNKNOWN.equals(assignment.role())) {
            fields.put(ArchitecturalRole.CLASSIFIER_FIELD, assignment.classifierId());
            if (assignment.reason() != null) {
                fields.put(ArchitecturalRole.REASON_FIELD, assignment.reason());
            }
        }
        return fields;
    }

    private void addUnknown(Map<UnknownKey, UnknownBucket> unknowns, String producer, RecordInfo record) {
        UnknownKey key = new UnknownKey(producer, record.recordKind(), record.category());
        unknowns.computeIfAbsent(key, UnknownBucket::new).add(record.id());
    }

    private Diagnostic unknownDiagnostic(UnknownBucket bucket, boolean distinctIds, String generationId) {
        // Both the count and the samples read the same collection, so they cannot disagree.
        List<String> ids = distinctIds ? List.copyOf(new java.util.LinkedHashSet<>(bucket.ids())) : bucket.ids();
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("producer", bucket.key().producer());
        details.put("recordKind", bucket.key().recordKind());
        details.put("category", bucket.key().category());
        details.put("count", ids.size());
        details.put("sampleIds", ids.stream().sorted().limit(SAMPLE_LIMIT).toList());
        return new Diagnostic(RoleClassificationDiagnosticCodes.UNKNOWN, DiagnosticSeverity.INFO,
                "Some records could not be assigned an architectural role.", ids.stream().sorted()
                .limit(SAMPLE_LIMIT).toList(), null, List.of(), UNKNOWN_ACTION, generationId, PRODUCER, details);
    }

    private Diagnostic invalidDiagnostic(RecordInfo record, String producer, String classifierId, String role,
            String generationId) {
        Map<String, Object> details = commonDetails(record, producer);
        details.put("classifierId", classifierId);
        if (role != null) {
            details.put("role", role);
        }
        return new Diagnostic(RoleClassificationDiagnosticCodes.INVALID, DiagnosticSeverity.WARN,
                "A role classifier returned an invalid or undeclared role.", List.of(record.id()),
                record.sourceLocation(), record.evidence(), INVALID_ACTION, generationId, PRODUCER, details);
    }

    private Diagnostic ambiguousDiagnostic(RecordInfo record, String producer, List<PositiveRole> positives,
            String generationId) {
        Map<String, Object> details = commonDetails(record, producer);
        details.put("classifierIds", positives.stream().map(PositiveRole::classifierId).distinct().toList());
        details.put("roles", positives.stream().map(PositiveRole::role).distinct().sorted().toList());
        return new Diagnostic(RoleClassificationDiagnosticCodes.AMBIGUOUS, DiagnosticSeverity.WARN,
                "Multiple distinct architectural roles were returned for one record.", List.of(record.id()),
                record.sourceLocation(), record.evidence(), AMBIGUOUS_ACTION, generationId, PRODUCER, details);
    }

    private Diagnostic failedDiagnostic(RecordInfo record, String producer, String classifierId, RuntimeException ex,
            String generationId) {
        Map<String, Object> details = commonDetails(record, producer);
        details.put("classifierId", classifierId);
        details.put("errorType", ex.getClass().getSimpleName());
        return new Diagnostic(RoleClassificationDiagnosticCodes.FAILED, DiagnosticSeverity.WARN,
                "A role classifier failed for one record.", List.of(record.id()), record.sourceLocation(),
                record.evidence(), FAILED_ACTION, generationId, PRODUCER, details);
    }

    private Map<String, Object> commonDetails(RecordInfo record, String producer) {
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("recordId", record.id());
        details.put("recordKind", record.recordKind());
        details.put("producer", producer);
        return details;
    }

    private void addProducerDiagnostic(Map<String, List<Diagnostic>> diagnosticsByProducer, String producer,
            Diagnostic diagnostic) {
        diagnosticsByProducer.computeIfAbsent(producer, ignored -> new ArrayList<>()).add(diagnostic);
    }

    private Map<String, RetrievalPlugin> pluginsById(List<RetrievalPlugin> plugins) {
        Map<String, RetrievalPlugin> byId = new LinkedHashMap<>();
        for (RetrievalPlugin plugin : plugins == null ? List.<RetrievalPlugin>of() : plugins) {
            if (plugin != null && plugin.descriptor() != null) {
                byId.putIfAbsent(plugin.descriptor().id(), plugin);
            }
        }
        return byId;
    }

    private String safeClassifierId(RoleClassifier classifier) {
        try {
            return classifier == null ? "unknown" : classifier.id();
        } catch (RuntimeException ex) {
            return "unknown";
        }
    }

    private String require(String value, String label) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(label + " is required");
        }
        return value.trim();
    }

    public record Result(
            List<Artifact> artifacts,
            List<Link> links,
            List<Diagnostic> diagnostics,
            Map<String, List<Diagnostic>> diagnosticsByProducer
    ) {
        public Result {
            artifacts = List.copyOf(artifacts == null ? List.of() : artifacts);
            links = List.copyOf(links == null ? List.of() : links);
            diagnostics = List.copyOf(diagnostics == null ? List.of() : diagnostics);
            diagnosticsByProducer = Map.copyOf(diagnosticsByProducer == null ? Map.of() : diagnosticsByProducer);
        }
    }

    private record Assignment(String role, String classifierId, String reason) {
        private static Assignment unknown() {
            return new Assignment(ArchitecturalRole.UNKNOWN, null, null);
        }
    }

    private record PositiveRole(String role, String classifierId, String reason) {
    }

    /** A role classifier that opts into FOREIGN artifacts, tagged with its owning plugin id. */
    private record ForeignClassifier(String pluginId, RoleClassifier classifier) {
    }

    private record RecordInfo(
            String id,
            String recordKind,
            String category,
            String sourceLocation,
            List<Evidence> evidence
    ) {
        private static RecordInfo artifact(Artifact artifact) {
            return new RecordInfo(artifact.id(), RoleClassificationContext.ARTIFACT, artifact.kind(),
                    artifact.sourceLocation(), artifact.evidence());
        }

        private static RecordInfo link(Link link) {
            String sourceLocation = link.evidence().isEmpty() ? null : link.evidence().getFirst().sourcePath();
            return new RecordInfo(link.id(), RoleClassificationContext.LINK, link.type(), sourceLocation,
                    link.evidence());
        }
    }

    private record UnknownKey(String producer, String recordKind, String category) implements Comparable<UnknownKey> {
        @Override
        public int compareTo(UnknownKey other) {
            return Comparator.comparing(UnknownKey::producer)
                    .thenComparing(UnknownKey::recordKind)
                    .thenComparing(UnknownKey::category)
                    .compare(this, other);
        }
    }

    private static final class UnknownBucket {
        private final UnknownKey key;
        private final List<String> ids = new ArrayList<>();

        private UnknownBucket(UnknownKey key) {
            this.key = key;
        }

        private void add(String id) {
            ids.add(id);
        }

        private UnknownKey key() {
            return key;
        }

        private List<String> ids() {
            return ids;
        }
    }
}
