package io.effective.retrieval.tests;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.EntrypointKindDeclaration;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.model.StructuralPlausibilityRule;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RebindingContext;
import io.effective.retrieval.core.api.plugin.ResolutionKeyDeriver;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.plugin.RoleClassifier;
import io.effective.retrieval.core.api.version.VersionConflictPlan;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/**
 * A real plugin as an older jar ran it, for upgrade tests (features 468, 469 and 470): the descriptor
 * reports {@code version}, links the old jar could not produce are dropped, and artifacts are rewritten
 * to what the old jar stored — element by element, or (feature 499, {@link #withArtifactLists}) as a
 * whole extractor output, for an old shape that folded several artifacts into one. Everything else
 * delegates; in particular the legacy plugin declares no cross-file aggregate kind.
 */
final class LegacyVersionPlugin implements RetrievalPlugin {
    private final RetrievalPlugin delegate;
    private final String version;
    private final Predicate<Link> droppedLink;
    private final UnaryOperator<List<Artifact>> legacyArtifacts;

    LegacyVersionPlugin(RetrievalPlugin delegate, String version) {
        this(delegate, version, link -> false);
    }

    LegacyVersionPlugin(RetrievalPlugin delegate, String version, Predicate<Link> droppedLink) {
        this(delegate, version, droppedLink, UnaryOperator.identity());
    }

    LegacyVersionPlugin(RetrievalPlugin delegate, String version, Predicate<Link> droppedLink,
            UnaryOperator<Artifact> legacyArtifact) {
        this.delegate = delegate;
        this.version = version;
        this.droppedLink = droppedLink;
        this.legacyArtifacts = artifacts -> artifacts.stream().map(legacyArtifact).toList();
    }

    private LegacyVersionPlugin(RetrievalPlugin delegate, String version,
            UnaryOperator<List<Artifact>> legacyArtifacts, Predicate<Link> droppedLink) {
        this.delegate = delegate;
        this.version = version;
        this.droppedLink = droppedLink;
        this.legacyArtifacts = legacyArtifacts;
    }

    /** Feature 499: rewrites each extractor's WHOLE output list, so an old shape may fold artifacts. */
    static LegacyVersionPlugin withArtifactLists(RetrievalPlugin delegate, String version,
            UnaryOperator<List<Artifact>> legacyArtifacts) {
        return new LegacyVersionPlugin(delegate, version, legacyArtifacts, link -> false);
    }

    @Override
    public PluginDescriptor descriptor() {
        PluginDescriptor d = delegate.descriptor();
        return new PluginDescriptor(d.id(), version, d.required(), d.optional(), d.artifactKinds(),
                d.linkTypes(), d.diagnostics(), d.integrations(), d.tools(), d.documentation(), d.surfaces(),
                d.workflows(), d.playbooks(), d.capabilities(), d.configSchema(), d.edgeTypeDeclarations(),
                d.structuralAttributes());
    }

    @Override
    public List<ArtifactExtractor> artifactExtractors() {
        return delegate.artifactExtractors().stream()
                .<ArtifactExtractor>map(extractor -> (root, context) ->
                        legacyArtifacts.apply(extractor.extract(root, context)))
                .toList();
    }

    @Override
    public List<LinkExtractor> linkExtractors() {
        return delegate.linkExtractors().stream()
                .<LinkExtractor>map(extractor -> context -> extractor.extract(context).stream()
                        .filter(droppedLink.negate())
                        .toList())
                .toList();
    }

    @Override
    public Set<String> reboundArtifactIds(List<Artifact> artifacts, Set<String> priorArtifactIds) {
        return delegate.reboundArtifactIds(artifacts, priorArtifactIds);
    }

    @Override
    public Set<String> reboundArtifactIds(List<Artifact> artifacts, RebindingContext context) {
        return delegate.reboundArtifactIds(artifacts, context);
    }

    @Override
    public Optional<VersionConflictPlan> versionConflictPlan() {
        return delegate.versionConflictPlan();
    }

    @Override
    public List<RoleClassifier> roleClassifiers() {
        return delegate.roleClassifiers();
    }

    @Override
    public Optional<ResolutionKeyDeriver> resolutionKeyDeriver() {
        return delegate.resolutionKeyDeriver();
    }

    @Override
    public String summarize(Artifact artifact) {
        return delegate.summarize(artifact);
    }

    @Override
    public List<EntrypointKindDeclaration> entrypointKinds() {
        return delegate.entrypointKinds();
    }

    @Override
    public List<StructuralPlausibilityRule> structuralPlausibilityRules() {
        return delegate.structuralPlausibilityRules();
    }
}
