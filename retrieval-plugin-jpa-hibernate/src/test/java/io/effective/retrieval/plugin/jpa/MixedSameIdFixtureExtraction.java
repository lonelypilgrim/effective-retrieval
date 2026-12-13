package io.effective.retrieval.plugin.jpa;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.ProjectProfile;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.ExtractionContext;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.version.FrameworkSelectionStore;
import io.effective.retrieval.core.api.version.VersionConflictPlan;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 122 US2/US4 test support: real-extracts the {@code mixed-same-id/} fixture's two modules through the
 * REAL {@link JpaEntityExtractor} + {@link JpaVersionStamper}, yielding a same-id
 * ({@code jpa.entity:com.acme.Patient}) entity pair carrying REAL javax (moduleA) and jakarta (moduleB)
 * version stamps at their real module-rooted relpaths. The pair is fed into the REAL
 * {@link io.effective.retrieval.core.runtime.index.IndexingCoordinator} two-phase dedup via
 * {@link #conflictPlugin(List)}, which carries the REAL {@link JpaHibernateRetrievalPlugin}
 * version-conflict plan (so the sentinel band/code/ids are plugin-supplied data, never test-fabricated).
 */
final class MixedSameIdFixtureExtraction {

    static final String FIXTURE = "src/test/resources/fixtures/mixed-same-id";
    static final String RELPATH_A = "moduleA/src/main/java/com/acme/Patient.java";
    static final String RELPATH_B = "moduleB/src/main/java/com/acme/Patient.java";

    private MixedSameIdFixtureExtraction() {
    }

    /**
     * The two same-id {@code jpa.entity:com.acme.Patient} artifacts, each carrying its REAL band:
     * {@code [0]} = javax (moduleA, relpath A &lt; B), {@code [1]} = jakarta (moduleB). The relpaths are
     * rooted at the module prefix so {@code min(relpath)} = moduleA's path, deterministically.
     */
    static List<Artifact> sameIdEntityPair() {
        Path projectRoot = Paths.get(FIXTURE).toAbsolutePath().normalize();
        Artifact moduleA = extractSingleEntity(projectRoot, "moduleA", RELPATH_A);
        Artifact moduleB = extractSingleEntity(projectRoot, "moduleB", RELPATH_B);
        return List.of(moduleA, moduleB);
    }

    /**
     * Extract the single {@code com.acme.Patient} entity from one module directory, then RE-ROOT its
     * {@code sourceLocation} (and the file-scope decision/stamp) to the project-relative
     * {@code <module>/src/main/java/...} relpath so the two modules collide on the same id while
     * carrying distinct, comparable bare relpaths.
     */
    private static Artifact extractSingleEntity(Path projectRoot, String module, String relpath) {
        Path moduleRoot = projectRoot.resolve(module).normalize();
        ProjectProfile profile = new ProjectProfile("jpa-122-" + module, moduleRoot, List.of(), List.of(),
                Map.of(), List.of(), Map.of(), "jpa-122-generation");
        ExtractionContext context = new ExtractionContext(profile, query -> null);
        context.setFrameworkSelectionStore(FrameworkSelectionStore.empty());
        ArtifactExtractor extractor = new JpaHibernateRetrievalPlugin().artifactExtractors().get(0);
        Artifact entity = extractor.extract(moduleRoot, context).stream()
                .filter(a -> "jpa.entity:com.acme.Patient".equals(a.id()))
                .findFirst().orElseThrow();
        return reRooted(entity, relpath);
    }

    /** Rebuild the entity at a project-relative relpath, repointing the file-scope decision id too. */
    private static Artifact reRooted(Artifact entity, String relpath) {
        Map<String, Object> fields = new java.util.LinkedHashMap<>(entity.fields());
        fields.put("frameworkDecisionId",
                "jpa-hibernate:jakarta-persistence:persistence-api:file:" + relpath);
        return new Artifact(entity.id(), entity.kind(), entity.module(), entity.name(),
                entity.qualifiedName(), entity.summary(), entity.searchableText(), relpath,
                Map.copyOf(fields), entity.producer(), entity.generationId(), entity.evidence());
    }

    /**
     * Two same-id entities carrying the IDENTICAL band (both jakarta, real-extracted from moduleB) at
     * distinct relpaths — the identical-band dedup case (US2 AS-3): no conflict, normal merge.
     */
    static List<Artifact> identicalBandEntityPair() {
        Path projectRoot = Paths.get(FIXTURE).toAbsolutePath().normalize();
        Artifact jakarta = extractSingleEntity(projectRoot, "moduleB", RELPATH_B);
        Artifact jakartaA = reRooted(jakarta, RELPATH_A);
        return List.of(jakartaA, jakarta);
    }

    /**
     * A thin plugin returning {@code artifacts} verbatim and exposing the REAL plugin's
     * {@link JpaHibernateRetrievalPlugin#versionConflictPlan()} so the coordinator's core dedup hook
     * resolves the conflict from plugin-supplied data.
     *
     * <p>The extractor ALSO registers each entity's file-scope decision into the coordinator-injected
     * store (re-running {@link JpaVersionStamper#stamp} on the pre-stamped artifacts is idempotent and
     * faithfully reproduces what the real extraction pass writes), so the two original file-scope
     * decisions are present in the coordinator's store before dedup — exactly as in the real pipeline.
     */
    static RetrievalPlugin conflictPlugin(List<Artifact> artifacts) {
        VersionConflictPlan plan = new JpaHibernateRetrievalPlugin().versionConflictPlan().orElseThrow();
        List<Artifact> copy = new ArrayList<>(artifacts);
        return new RetrievalPlugin() {
            @Override
            public PluginDescriptor descriptor() {
                return new PluginDescriptor("jpa-hibernate", "0.1.0", List.of(), List.of(), List.of(),
                        List.of(), List.of(), List.of(), List.of(), List.of());
            }

            @Override
            public List<ArtifactExtractor> artifactExtractors() {
                return List.of((root, context) -> {
                    // Write the file-scope decisions into the coordinator-injected store (mirrors the real
                    // extraction pass) while returning the already-stamped artifacts unchanged.
                    JpaVersionStamper.stamp(copy, context);
                    return copy;
                });
            }

            @Override
            public Optional<VersionConflictPlan> versionConflictPlan() {
                return Optional.of(plan);
            }
        };
    }
}
