package io.effective.retrieval.core.runtime.service;

import io.effective.retrieval.cluster.core.ClusteringConfig;
import io.effective.retrieval.cluster.core.ClusteringLinkScope;
import io.effective.retrieval.cluster.core.DefaultClusterIndexingStep;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.plugin.LinkFieldProjection;
import io.effective.retrieval.core.runtime.index.IndexingCoordinator;
import io.effective.retrieval.core.runtime.context.RelatedExpansionPolicy;
import io.effective.retrieval.core.runtime.schema.EdgeTypeRegistry;
import io.effective.retrieval.core.runtime.schema.LinkTypeGroupRegistry;
import io.effective.retrieval.core.runtime.schema.SchemaRegistry;
import io.effective.retrieval.core.runtime.schema.StructuralAttributeRegistry;
import io.effective.retrieval.core.runtime.index.IndexingException;
import io.effective.retrieval.core.runtime.index.IndexingManifestStore;
import io.effective.retrieval.core.runtime.index.ManifestFreshnessProbe;
import io.effective.retrieval.core.runtime.index.ManifestStatusReader;
import io.effective.retrieval.core.runtime.cluster.ClusterRetrievalService;
import io.effective.retrieval.core.runtime.structure.ArtifactStructureService;
import io.effective.retrieval.core.runtime.structure.StructureProviderRegistry;
import io.effective.retrieval.graph.snapshot.CachingGraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphSnapshotStore;
import io.effective.retrieval.graph.snapshot.GraphTraversalService;
import io.effective.retrieval.index.lucene.LuceneArtifactSearch;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.ServiceLoader;
import java.util.Set;
import java.util.TreeSet;
import java.util.stream.Collectors;

public final class RetrievalRuntimeFactory {
    EmbeddingDocuments embeddings(String kind) {return EmbeddingDocuments.select(plugins,kind);}
    <T> T serviceProvider(Class<T> type,String kind) {
        return optionalServiceProvider(type,kind).orElseThrow();
    }
    <T> java.util.Optional<T> optionalServiceProvider(Class<T> type,String kind) {
        return plugins.stream().filter(type::isInstance).filter(p->p.descriptor().artifactKinds().contains(kind))
                .map(type::cast).reduce((a,b)->{throw new IllegalArgumentException("ambiguous_provider");});
    }
    boolean ownsServiceEdge(String producer,String kind,String relation) {
        return plugins.stream().map(io.effective.retrieval.core.api.plugin.RetrievalPlugin::descriptor)
                .anyMatch(d->d.id().equals(producer) && d.artifactKinds().contains(kind) && d.linkTypes().contains(relation));
    }
    private final List<RetrievalPlugin> plugins;
    private final EdgeTypeRegistry edgeTypeRegistry;
    // Feature 249 (FR-003, D3): the plugin-contributed entrypoint-kind registry, built ONCE here from the
    // loaded plugins' entrypointKinds() (mirror EdgeTypeRegistry), injected into RetrievalService in
    // create(). A same-kind/different-chain conflict throws IllegalStateException here, fail-fast (H-1).
    private final io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry entrypointKindRegistry;
    // Feature 272 (T014/T015): the structural-attribute registry, built ONCE here from the loaded
    // plugins' structuralAttributes() (mirror EdgeTypeRegistry). A conflicting/illegal/unknown-kind
    // declaration throws IllegalStateException here, fail-fast, with no project index required. Its
    // projection() is handed to the LuceneArtifactSearch in create() so the generic attr.<key> index
    // loop fires.
    private final StructuralAttributeRegistry structuralAttributeRegistry;
    // Feature 501: the context-packet policy, built once from the plugins' accepted packet declarations, and the
    // registry's packet lines plus the policy's own (unowned, conflict, baseline collision).
    private final RelatedExpansionPolicy packetExpansionPolicy;
    private final List<String> packetExpansionDiagnostics;
    private final Set<String> appendixFollows;
    private final List<String> appendixFollowDiagnostics;
    private final Map<String, List<String>> servedLinkFields;
    private final List<String> servedLinkFieldDiagnostics;
    private final LinkFieldProjection linkFieldProjection;

    private RetrievalRuntimeFactory(List<RetrievalPlugin> plugins) {
        this.plugins = List.copyOf(plugins == null ? List.of() : plugins);
        // Feature 178 (FR-003/FR-004a): build + validate the edge-type registry ONCE here, on the real
        // production boot path (localDefault()/create()/withPlugins() all funnel through this constructor —
        // the genuine MCP/CLI startup, NOT the test-only ServiceLoaderPluginCatalog.validate seam, 175
        // lesson). A declared-metadata inconsistency (conflicting metadata / malformed declaration) throws
        // IllegalStateException HERE, fail-fast, with no project index required. The built registry is
        // STORED so create(Path) hands the SAME instance to the IndexingCoordinator (no rebuild, FR-009).
        List<PluginDescriptor> descriptors = this.plugins.stream()
                .map(RetrievalPlugin::descriptor)
                .toList();
        this.edgeTypeRegistry = EdgeTypeRegistry.build(descriptors, new SchemaRegistry());
        // Feature 249 (FR-003, D3): build the entrypoint-kind registry from the SAME plugin list (the hook
        // lives on RetrievalPlugin, not the descriptor), alongside the EdgeTypeRegistry build.
        this.entrypointKindRegistry =
                io.effective.retrieval.core.runtime.trace.EntrypointKindRegistry.build(this.plugins);
        // Feature 272 (T014/T015): the structural-attribute registry is validated against the set of
        // registered artifact kinds (the same vocabulary EdgeTypeRegistry/queryGraph use) so an
        // unknown-kind declaration fails fast at boot.
        Set<String> registeredKinds = descriptors.stream()
                .flatMap(descriptor -> descriptor.artifactKinds().stream())
                .collect(Collectors.toCollection(TreeSet::new));
        this.structuralAttributeRegistry =
                StructuralAttributeRegistry.build(descriptors, registeredKinds);
        // Feature 501: the one ServiceLoader scan of LinkTypeSemanticContribution, owned by THIS factory's plugins
        // (a plugin may only declare expansion for its own link types). Built here, not per request and not in a
        // static holder, so a provider failure surfaces at construction.
        Map<String, Set<String>> owned = new LinkedHashMap<>();
        for (PluginDescriptor descriptor : descriptors) {
            if (descriptor != null && descriptor.linkTypes() != null) {
                owned.computeIfAbsent(descriptor.id(), id -> new LinkedHashSet<>()).addAll(descriptor.linkTypes());
            }
        }
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        LinkTypeGroupRegistry groups = LinkTypeGroupRegistry.fromServiceLoader(
                loader == null ? RetrievalRuntimeFactory.class.getClassLoader() : loader,
                LinkTypeGroupRegistry.OwnershipOracle.of(owned));
        this.packetExpansionPolicy = new RelatedExpansionPolicy(groups.packetExpansions());
        List<String> packetDiagnostics = new ArrayList<>();
        groups.diagnostics().stream().filter(line -> line.startsWith("linktype.packet.")).forEach(packetDiagnostics::add);
        packetDiagnostics.addAll(packetExpansionPolicy.diagnostics());
        this.packetExpansionDiagnostics = List.copyOf(packetDiagnostics);
        // Feature 526: the same scan's accepted appendix follows, handed to every service this factory creates.
        this.appendixFollows = Set.copyOf(groups.acceptedAppendixFollows().keySet());
        this.appendixFollowDiagnostics = groups.diagnostics().stream()
                .filter(line -> line.startsWith("linktype.appendix.")).toList();
        // Feature 529: the same scan's accepted served-field declarations, one projection for every service.
        this.servedLinkFields = groups.acceptedServedLinkFields();
        this.servedLinkFieldDiagnostics = groups.diagnostics().stream()
                .filter(line -> line.startsWith("linktype.fields.")).toList();
        this.linkFieldProjection = LinkFieldProjection.of(servedLinkFields);
    }

    /** Feature 501: the context-packet policy every service this factory creates assembles with. */
    public RelatedExpansionPolicy packetExpansionPolicy() {
        return packetExpansionPolicy;
    }

    /** Feature 501: the coded packet-expansion lines raised while building {@link #packetExpansionPolicy()}. */
    public List<String> packetExpansionDiagnostics() {
        return packetExpansionDiagnostics;
    }

    /** Feature 526: the link types every service this factory creates follows in the search appendix. */
    public Set<String> appendixFollows() {
        return appendixFollows;
    }

    /** Feature 526: the coded {@code linktype.appendix.*} lines raised while resolving {@link #appendixFollows()}. */
    public List<String> appendixFollowDiagnostics() {
        return appendixFollowDiagnostics;
    }

    /** Feature 529: the accepted served-field declarations, link type → served keys in order (types sorted). */
    public Map<String, List<String>> servedLinkFields() {
        return servedLinkFields;
    }

    /** Feature 529: the coded {@code linktype.fields.*} lines raised while resolving {@link #servedLinkFields()}. */
    public List<String> servedLinkFieldDiagnostics() {
        return servedLinkFieldDiagnostics;
    }

    /** Feature 272: the structural-attribute registry built at construction (Increment 2 validator). */
    public StructuralAttributeRegistry structuralAttributeRegistry() {
        return structuralAttributeRegistry;
    }

    /** Feature 178: the edge-type registry built at construction, for core consumers (181/182). */
    public EdgeTypeRegistry edgeTypeRegistry() {
        return edgeTypeRegistry;
    }

    public static RetrievalRuntimeFactory localDefault() {
        List<RetrievalPlugin> plugins = ServiceLoader.load(RetrievalPlugin.class)
                .stream()
                .map(ServiceLoader.Provider::get)
                .toList();
        return new RetrievalRuntimeFactory(plugins);
    }

    public static RetrievalRuntimeFactory withPlugins(List<RetrievalPlugin> plugins) {
        return new RetrievalRuntimeFactory(plugins);
    }

    public ManifestFreshnessProbe indexFreshnessProbe() {
        var manifests = new IndexingManifestStore();
        var versions = plugins.stream().map(RetrievalPlugin::descriptor).toList();
        return ManifestFreshnessProbe.manifestBacked(new ManifestStatusReader(), (root, generation) -> {
            try {
                return manifests.load(IndexingCoordinator.manifestPath(root))
                        .filter(manifest -> generation.equals(manifest.generationId()))
                        .filter(manifest -> manifest.matchesPluginVersions(versions))
                        .isPresent();
            } catch (IndexingException ex) {
                return false;
            }
        });
    }

    public RetrievalService create(Path projectRoot) {
        Objects.requireNonNull(projectRoot, "projectRoot");
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        // Feature 272 (T015): hand the search instance the structural-attribute projection (kind ->
        // declared core-api records) so the generic attr.<key> index loop fires on every fromArtifact
        // site. Set post-construction (registry known only after plugin load); the index-lucene module
        // never imports core-runtime — it sees only the projection's core-api record map.
        search.setStructuralAttributeProjection(structuralAttributeRegistry.projection());
        // Feature 136: the warm-server caching store — parses the graph snapshot ONCE per generation and
        // reuses it across read-model calls (the inherited save/build are unchanged; a re-index rewrites
        // the file → mtime/size change → cache miss → reload).
        GraphSnapshotStore graphStore = new CachingGraphSnapshotStore();
        IndexingManifestStore manifestStore = new IndexingManifestStore();
        IndexingCoordinator coordinator = new IndexingCoordinator(search, graphStore, manifestStore, plugins);
        // Feature 178 (FR-009): hand the coordinator the SAME registry instance built in the constructor
        // (the stored field) so emitManualLinks sources its known-type policy from it — NOT a rebuild.
        coordinator.setEdgeTypeRegistry(edgeTypeRegistry);
        // Wire the real clustering step; IndexingCoordinator runs it only when the project opts in
        // with pluginSettings.clustering.enabled=true (default false). Without this wiring,
        // an enabled project would still use the no-op
        // ClusterIndexingStep.disabled() and list_clusters always returns clustering.not_indexed.
        // Feature 371: clustering reads its own FROZEN scope, not the shared link-type registry.
        // A registry-driven scope would make clustering follow every newly declared link type and
        // admit every newly declared artifact kind, changing the projection as a side-effect of a
        // vocabulary move (SC-013).
        ClusteringLinkScope clusteringRegistry = ClusteringLinkScope.frozen();
        coordinator.setClusterStep(new DefaultClusterIndexingStep(clusteringRegistry, ClusteringConfig.defaults()));
        ArtifactStructureService structureService =
                new ArtifactStructureService(StructureProviderRegistry.fromServiceLoader());
        ClusterRetrievalService clusterRetrievalService = new ClusterRetrievalService();
        // Feature 204 (C1 fix): compute the declared artifact-kind vocabulary from the plugin descriptor
        // list THIS factory already holds (the factory's SchemaRegistry is discarded after EdgeTypeRegistry
        // build and never reaches the service). Injected so queryGraph validates where={kind} (FR-007).
        Set<String> declaredKinds = plugins.stream()
                .map(io.effective.retrieval.core.api.plugin.RetrievalPlugin::descriptor)
                .flatMap(descriptor -> descriptor.artifactKinds().stream())
                .collect(Collectors.toCollection(TreeSet::new));
        // Feature 529: the walker carries the accepted served-field projection; traverse and explain_related read
        // it from the same instance, so one declaration feeds all three surfaces.
        return new RetrievalService(coordinator, search, new GraphTraversalService(linkFieldProjection), graphStore,
                manifestStore, projectRoot)
                .withStructureService(structureService)
                .withClusterRetrievalService(clusterRetrievalService)
                // Feature 181 (FR-005): hand the SAME built+validated registry to FixContextService so the
                // .er/risk-rules.yaml loader validates edge-type references on every risk/assemble call.
                .withEdgeTypeRegistry(edgeTypeRegistry)
                // Feature 249 (FR-003, D3): the plugin-contributed entrypoint-kind registry for the
                // registry-driven trace_boundary_flow forward recognition + handler resolution.
                .withEntrypointKindRegistry(entrypointKindRegistry)
                // Feature 337 (FR-001a): built from the SAME plugin list, alongside the entrypoint-kind
                // registry — the hook lives on RetrievalPlugin, not the descriptor.
                .withStructuralPlausibilityRegistry(
                        io.effective.retrieval.core.runtime.index.StructuralPlausibilityRegistry
                                .build(this.plugins))
                // Feature 204 (C1 fix): the declared-kind vocabulary for queryGraph where={kind} validation.
                .withDeclaredArtifactKinds(declaredKinds)
                // Feature 501: the SAME policy instance for every service, built once at construction.
                .withPacketExpansionPolicy(packetExpansionPolicy)
                // Feature 526: the SAME accepted appendix follows for every service, from the same scan.
                .withAppendixFollows(appendixFollows)
                // Feature 272 (T037): the structural-attribute registry for structuralSearch validation +
                // confidence/cardinality lookup (the SAME instance whose projection() drives the index).
                .withStructuralAttributeRegistry(structuralAttributeRegistry);
    }

    public java.util.Map<String,String> pluginVersions() {
        return plugins.stream().collect(java.util.stream.Collectors.toUnmodifiableMap(
                p -> p.descriptor().id(), p -> p.descriptor().version()));
    }

    public io.effective.retrieval.core.api.plugin.InvocationProvider invocationProvider() {
        return plugins.stream().filter(p -> p.descriptor().artifactKinds().contains("java.method")
                        && p.descriptor().linkTypes().contains("calls"))
                .filter(io.effective.retrieval.core.api.plugin.InvocationProvider.class::isInstance)
                .map(io.effective.retrieval.core.api.plugin.InvocationProvider.class::cast)
                .reduce((a,b) -> { throw new IllegalStateException("ambiguous_invocation_provider"); })
                .orElseThrow().forRequest();
    }

    io.effective.retrieval.core.api.plugin.TestIdentityProvider testIdentity() {
        return plugins.stream().filter(p -> p.descriptor().artifactKinds().contains("test.junit.method")
                        && p.descriptor().linkTypes().contains("same_method_as"))
                .filter(io.effective.retrieval.core.api.plugin.TestIdentityProvider.class::isInstance)
                .map(io.effective.retrieval.core.api.plugin.TestIdentityProvider.class::cast)
                .reduce((a,b)->{throw new IllegalStateException("ambiguous_test_provider");}).orElseThrow();
    }

    public List<io.effective.retrieval.core.api.plugin.StatementProvider> statementProviders() {
        return plugins.stream().filter(io.effective.retrieval.core.api.plugin.StatementProvider.class::isInstance)
                .map(io.effective.retrieval.core.api.plugin.StatementProvider.class::cast).toList();
    }

    public int declarationLine(String id, String source, int start) {
        int line=0;
        for (var plugin:plugins) {
            if (plugin instanceof io.effective.retrieval.core.api.plugin.DeclarationAnchorProvider anchors) {
                int result=anchors.declarationLine(id,source,start);
                if (result<0 || result!=0 && line!=0) return 0;
                if (result!=0) line=result;
            }
        }
        return line;
    }

    public List<String> activePluginIds() {
        return plugins.stream()
                .map(plugin -> plugin.descriptor().id())
                .toList();
    }

}
