package io.effective.retrieval.plugin.entrypointxml;

import io.effective.retrieval.core.api.model.EntrypointKindDeclaration;
import io.effective.retrieval.core.api.model.PluginConfigKey;
import io.effective.retrieval.core.api.model.PluginDependency;
import io.effective.retrieval.core.api.model.PluginDescriptor;
import io.effective.retrieval.core.api.plugin.ArtifactExtractor;
import io.effective.retrieval.core.api.plugin.LinkExtractor;
import io.effective.retrieval.core.api.plugin.RetrievalPlugin;
import io.effective.retrieval.core.api.plugin.RoleClassifier;
import java.util.List;

/**
 * Feature 261 (D-1a-i) — the XML-DSL entrypoint-fallback plugin. It reads profile-declared selector rules
 * from {@code pluginSettings.entrypoint-xml.rules} (NO framework name in code), mints one
 * {@code entrypoint.profile} artifact per matched XML config element ({@code role.entry}, INFERRED
 * element-site evidence, optional {@code urlPatterns}), and resolves each declared Java handler by a
 * name-&gt;method scan over indexed {@code java.method} ids, minting one plugin-owned, namespaced
 * {@code entrypoint.profile.handled_by} link per matched method (never the shared {@code calls} edge,
 * mirroring {@code annotation-entrypoint}'s {@code *.handled_by} bridge — C11a/FR-010).
 *
 * <p>{@link #entrypointKinds()} registers {@code entrypoint.profile} with the single-hop handler chain
 * {@code [entrypoint.profile.handled_by]} and {@code terminalFanOut=true}: when the name-&gt;method scan
 * matches &gt;1 overload the core read model fans out to one candidate row per match and emits
 * {@code entrypoint.ambiguous_handler} (FR-007/FR-008). Core depends on this plugin not at all.
 */
public class EntrypointXmlRetrievalPlugin implements RetrievalPlugin {

    static final String PLUGIN_ID = "entrypoint-xml";
    // Feature 510: 0.2.0 — handlers named by bean id (class-only capture re-extracts an older index).
    // Feature 511: 0.2.1 — a class-only handler's value is in the search text and summary (re-extracts 0.2.0).
    static final String VERSION = "0.2.1";
    // Feature 263: entrypoint-xml becomes an ADDITIVE co-producer of the reused 256 `writes` link type
    // (entity-auto service entrypoint → db.table). Declared in the descriptor's linkTypes() so the edge-type
    // registry derives the co-ownership; never the shared `calls` edge (C11a/FR-008).
    static final String WRITES_LINK_TYPE = "writes";

    private static final PluginDescriptor DESCRIPTOR = new PluginDescriptor(
            PLUGIN_ID, VERSION,
            // FR-016: the Java-indexing substrate is required (the name->method scan resolves handlers
            // against indexed java.method ids); declared so the fail-fast dependency check is
            // manifest-visible.
            List.of(new PluginDependency("PLUGIN", "java-source", "[0.1.0,1.0.0)", false,
                    "No handler links can be minted without indexed java.method ids.")),
            // Feature 510: a handler value naming a bean resolves through spring-beans' artifacts (by artifact
            // contract only); without that plugin, bean-id handlers give handler_ref_unresolved.
            List.of(new PluginDependency("PLUGIN", "spring-beans", "", true,
                    "Handler values that name a bean id stay unresolved")),
            // Feature 262 (D-1a-ii): the two new fixed kinds join 261's entrypoint.profile.
            List.of(EntrypointXmlArtifactExtractor.KIND, EntrypointXmlArtifactExtractor.SERVICE_KIND,
                    EntrypointXmlArtifactExtractor.SERVICE_ROUTE_KIND),
            // Plugin-OWNED namespaced bridge link types (entrypoint -> java.method + route -> service) so the
            // entrypoint handler-resolution chain does NOT overload the shared 'calls' edge (C11a/FR-010).
            List.of(EntrypointXmlHandlerLinkExtractor.LINK_TYPE,
                    EntrypointXmlHandlerLinkExtractor.SERVICE_LINK_TYPE,
                    EntrypointXmlInvokesServiceLinkExtractor.LINK_TYPE,
                    // Feature 263: additive co-production of the reused 256 `writes` link type.
                    WRITES_LINK_TYPE,
                    // Feature 510: entrypoint → spring.bean when the handler value names a bean.
                    EntrypointXmlHandlerLinkExtractor.HANDLER_BEAN_LINK_TYPE),
            // entrypoint.ambiguous_handler / entrypoint.unresolved_handler are core-emitted at trace time.
            // entrypoint.profile.ambiguous_service (FR-003b) is plugin-emitted at index time by the join.
            List.of(EntrypointXmlArtifactExtractor.PARSE_ERROR_CODE,
                    EntrypointXmlArtifactExtractor.DUPLICATE_ID_CODE,
                    EntrypointXmlConfig.MALFORMED_CODE,
                    EntrypointXmlInvokesServiceLinkExtractor.AMBIGUOUS_SERVICE_CODE,
                    // Feature 510: link-pass outcomes of a handler value that names no indexed type.
                    EntrypointXmlHandlerLinkExtractor.HANDLER_REF_UNRESOLVED_CODE,
                    EntrypointXmlHandlerLinkExtractor.HANDLER_BEAN_AMBIGUOUS_CODE),
            List.of(), List.of(), List.of(), List.of(), List.of(), List.of(), List.of(),
            List.of(new PluginConfigKey("rules", "list<map>", List.of(),
                    "Declarative XML selector rules (files/element/where/idAttributes/urlAttribute/handler) "
                            + "that mint entrypoint.profile entrypoints. No default — unconfigured mints "
                            + "nothing.")));

    private final EntrypointXmlArtifactExtractor artifactExtractor = new EntrypointXmlArtifactExtractor();
    private final EntrypointXmlHandlerLinkExtractor handlerLinkExtractor =
            new EntrypointXmlHandlerLinkExtractor();
    private final EntrypointXmlInvokesServiceLinkExtractor invokesServiceLinkExtractor =
            new EntrypointXmlInvokesServiceLinkExtractor();
    private final EntrypointXmlRoleClassifier roleClassifier = new EntrypointXmlRoleClassifier();

    @Override
    public PluginDescriptor descriptor() {
        return DESCRIPTOR;
    }

    @Override
    public List<RoleClassifier> roleClassifiers() {
        return List.of(roleClassifier);
    }

    @Override
    public List<ArtifactExtractor> artifactExtractors() {
        return List.of((projectRoot, context) -> artifactExtractor.extract(projectRoot,
                context.projectProfile(), context::accepts, context::emit));
    }

    @Override
    public List<LinkExtractor> linkExtractors() {
        return List.of(context -> {
            List<io.effective.retrieval.core.api.model.Link> links =
                    new java.util.ArrayList<>(handlerLinkExtractor.extract(context.artifacts(), context::emit));
            // Feature 262: the cross-DSL join (route -> service by name); ambiguous_service WARN via emit.
            links.addAll(invokesServiceLinkExtractor.extract(context.artifacts(), context::emit));
            // Feature 263: the entity-auto persistence terminal (service -> db.table `writes`). For every
            // DISTINCT persistence-terminal descriptor declared on a service rule, run the writes extractor
            // over the full artifact set. Descriptor absent → no descriptors → no `writes` links (byte-
            // identical 262). The config's malformed-rule WARNs were already emitted by the artifact pass, so
            // a no-op sink here avoids double-emission.
            links.addAll(persistenceTerminalLinks(context));
            return links;
        });
    }

    /**
     * Feature 263 — collect the DISTINCT {@code {engine, linkType}} persistence-terminal descriptors from the
     * profile's service rules and mint the entity-auto {@code writes} links for each. Distinct so two service
     * rules sharing one descriptor do not double-mint; the {@code writes} link id embeds the service + table
     * ids so duplicates across descriptors would in any case dedupe at materialization.
     */
    private List<io.effective.retrieval.core.api.model.Link> persistenceTerminalLinks(
            io.effective.retrieval.core.api.plugin.LinkContext context) {
        EntrypointXmlConfig config = EntrypointXmlConfig.fromSettings(
                context.projectProfile() == null ? java.util.Map.of()
                        : context.projectProfile().pluginSettings(),
                diagnostic -> { /* malformed-rule WARNs already emitted by the artifact pass */ });
        java.util.Set<EntrypointXmlRule.PersistenceTerminal> descriptors = new java.util.LinkedHashSet<>();
        for (EntrypointXmlRule rule : config.rules()) {
            if (rule.persistenceTerminal() != null) {
                descriptors.add(rule.persistenceTerminal());
            }
        }
        List<io.effective.retrieval.core.api.model.Link> links = new java.util.ArrayList<>();
        for (EntrypointXmlRule.PersistenceTerminal descriptor : descriptors) {
            links.addAll(new EntrypointXmlWritesTableLinkExtractor(descriptor.engine(),
                    descriptor.linkType()).extract(context.artifacts()));
        }
        return links;
    }

    /**
     * Feature 261 (FR-009): register {@code entrypoint.profile} with the single-hop handler chain
     * {@code [entrypoint.profile.handled_by]} and {@code terminalFanOut=true} so the registry-driven
     * {@code trace_boundary_flow} resolves the handler to the underlying {@code java.method}(s) and, when
     * &gt;1 overload matched, fans out to one candidate row per match with an
     * {@code entrypoint.ambiguous_handler} diagnostic.
     */
    @Override
    public List<EntrypointKindDeclaration> entrypointKinds() {
        return List.of(
                // 261 (UNCHANGED): direct-Java route, single-hop, terminal fan-out (overloads).
                new EntrypointKindDeclaration(EntrypointXmlArtifactExtractor.KIND,
                        List.of(EntrypointXmlHandlerLinkExtractor.LINK_TYPE), true),
                // 262: service definition, single-hop java terminal, terminal fan-out (overloads).
                new EntrypointKindDeclaration(EntrypointXmlArtifactExtractor.SERVICE_KIND,
                        List.of(EntrypointXmlHandlerLinkExtractor.SERVICE_LINK_TYPE), true),
                // 262: service-routed request-map, 2-hop chain [invokes_service, service.handled_by]. The
                // hop-2 link type EQUALS the service kind's own terminal (FR-008, §5.1.1 chain equality).
                new EntrypointKindDeclaration(EntrypointXmlArtifactExtractor.SERVICE_ROUTE_KIND,
                        List.of(EntrypointXmlInvokesServiceLinkExtractor.LINK_TYPE,
                                EntrypointXmlHandlerLinkExtractor.SERVICE_LINK_TYPE), true));
    }
}
