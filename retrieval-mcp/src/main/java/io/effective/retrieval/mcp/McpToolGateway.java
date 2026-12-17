package io.effective.retrieval.mcp;

import io.effective.retrieval.core.api.model.PluginToolDescriptor;
import io.effective.retrieval.core.api.model.RetrievalStatus;
import io.effective.retrieval.mcp.madd.MaddContext;
import io.effective.retrieval.mcp.madd.MaddDeliveryDecision;
import io.effective.retrieval.mcp.tools.GetArtifactTool;
import io.effective.retrieval.mcp.tools.ImpactTool;
import io.effective.retrieval.mcp.tools.SearchArtifactsTool;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Supplier;

public class McpToolGateway {
    private final Map<String, Handler> handlers = new LinkedHashMap<>();
    private final McpResponseTruncator truncator = new McpResponseTruncator();
    // Feature 179: the MADD context (cache + config + generation/binding suppliers). Null when MADD
    // is not wired (e.g. minimal test gateways) — the callTool seam then delivers directly + truncates.
    private MaddContext maddContext;
    // Feature 316: connect-time index status for initialize.instructions. Null when no facade is
    // wired (minimal test gateways) — initialize then renders doctrine-only instructions rather
    // than fabricating a state.
    private Supplier<RetrievalStatus> statusSupplier;
    private volatile RetrievalStatus lastObservedStatus;

    public void register(PluginToolDescriptor descriptor, Function<Map<String, Object>, Object> handler) {
        if (descriptor.maxResponseSize() <= 0) {
            throw new IllegalArgumentException("Plugin tool must declare response bounds");
        }
        handlers.put(descriptor.name(), new Handler(descriptor, handler));
    }

    private Runnable sessionReset = () -> {};
    void onInitialize(Runnable reset) { sessionReset=reset; }
    void initializeSession() { sessionReset.run(); }

    private boolean selected;

    boolean selected() { return selected; }

    void select(List<String> names) {
        var chosen = new LinkedHashMap<String, Handler>();
        for (String name : names) {
            if (!handlers.containsKey(name) || chosen.put(name, handlers.get(name)) != null)
                throw new IllegalArgumentException("Invalid ER_MCP_TOOLS selection");
        }
        if (!chosen.containsKey("read_cached_result")) maddContext = null;
        handlers.clear();
        handlers.putAll(chosen);
        selected = true;
    }

    public void registerSearchArtifacts(SearchArtifactsTool tool) {
        register(tool.descriptor(), tool::handle);
    }

    public void registerGetArtifact(GetArtifactTool tool) {
        register(tool.descriptor(), tool::handle);
    }

    public void registerImpact(ImpactTool tool) {
        register(tool.descriptor(), tool::handle);
    }

    /**
     * Feature 179 (R1): {@code invoke} now returns the RAW handler result. Hard truncation was
     * RELOCATED out of here into the {@code McpServerMain.callTool} seam so the MADD decision runs
     * on the FULL canonical payload BEFORE truncation (FR-005). Direct delivery re-applies
     * {@code truncator.enforce} at the seam, preserving pre-MADD behavior byte-for-byte.
     */
    /**
     * Feature 383: run after every tool call, whether it returned or threw. Installed by
     * {@code McpServerMain.gatewayForTier} to release the dispatch thread's bound-project
     * hand-out, which is what stops a finished read from holding a cache slot indefinitely.
     * Defaults to a no-op so gateways built without a facade behave exactly as before.
     *
     * <p><b>Assumes calls do not nest.</b> The release is unconditional, so a handler that
     * re-entered {@link #invoke} would have the inner call's {@code finally} drop the outer
     * call's hold. There is exactly one production {@code invoke} call site
     * ({@code McpServerMain.callTool}) and no nesting; a nesting handler would need a depth
     * counter here. Stated rather than guarded, because a counter today would be machinery
     * protecting a case that does not exist.
     */
    private Runnable afterCall = () -> { };

    void installAfterCallHook(Runnable hook) {
        this.afterCall = hook == null ? () -> { } : hook;
    }

    public Object invoke(String name, Map<String, Object> input) {
        Handler handler = handlers.get(name);
        if (handler == null) {
            throw new IllegalArgumentException("Plugin tool is not enabled: " + name);
        }
        try {
            return handler.function().apply(input == null ? Map.of() : input);
        } finally {
            afterCall.run();
        }
    }

    /**
     * Feature 179: invoke + the relocated hard truncation, for direct callers/tests that want the
     * legacy bounded contract {@code invoke} used to return inline. The production callTool seam
     * does NOT use this (it sizes/decides on the FULL canonical payload first, then enforces).
     */
    public Object invokeBounded(String name, Map<String, Object> input) {
        Handler handler = handlers.get(name);
        if (handler == null) {
            throw new IllegalArgumentException("Plugin tool is not enabled: " + name);
        }
        Object result;
        try {
            result = handler.function().apply(input == null ? Map.of() : input);
        } finally {
            afterCall.run();
        }
        return truncator.enforce(handler.descriptor(), result);
    }

    public List<PluginToolDescriptor> descriptors() {
        return handlers.values().stream()
                .map(Handler::descriptor)
                .toList();
    }

    /** Feature 179: keyed descriptor lookup so the callTool seam can read {@code maxResponseSize()}. */
    public Optional<PluginToolDescriptor> descriptorFor(String name) {
        Handler handler = handlers.get(name);
        return handler == null ? Optional.empty() : Optional.of(handler.descriptor());
    }

    /** Feature 179: the shared truncator, re-applied at the seam for direct/cached delivery. */
    public McpResponseTruncator truncator() {
        return truncator;
    }

    /** Feature 179: installs the MADD context (cache + config + generation/binding suppliers). */
    public void installMadd(MaddContext context) {
        this.maddContext = context;
    }

    public MaddContext maddContext() {
        return maddContext;
    }

    /**
     * Feature 316: installs the connect-time index-status source used by {@code initialize}.
     *
     * <p>The supplier MUST be bind-free and snapshot-free (see
     * {@code McpRetrievalFacade.connectTimeIndexStatus()}); wiring the auto-binding
     * {@code indexStatus()} here would put a Lucene load on every connect to an unbound server.
     */
    public void installStatusSupplier(Supplier<RetrievalStatus> supplier) {
        this.statusSupplier = supplier;
    }

    /**
     * The most recently OBSERVED status, without invoking the supplier (feature 370).
     *
     * <p>The production supplier is {@code McpRetrievalFacade::connectTimeIndexStatus}, which that
     * class documents as "not free": it reads the async job store and the manifest, attempts the
     * cross-process writer lock, and can PERSIST a recovered record (feature 248). It is designed
     * to be called once, at connect.
     *
     * <p>The call trace needs the bound generation on every recorded call, and calling the supplier
     * that often would make an observe-only feature write durable state, contend for the indexer's
     * lock, and add two file reads per tool call — breaking FR-010 in a way response-byte identity
     * cannot see. So it reads THIS instead: whatever {@code initialize} already computed, and
     * {@code null} until it has. {@code initialize} is today the ONLY production writer of this
     * cache. Feature 442: the trace label now reads {@link #traceGenerationOrNull()}, which prefers the
     * served generation of the active binding; this cache is its unbound fallback.
     */
    public RetrievalStatus cachedStatusOrNull() {
        return lastObservedStatus;
    }

    /**
     * Feature 442: what the active binding has SERVED. {@code bound} separates "nothing is bound" (the
     * connect-time cache may stand in) from "bound, but nothing served yet" (the label is null, never
     * another binding's).
     */
    public record ServedGeneration(boolean bound, String generationId) {
        public static final ServedGeneration UNBOUND = new ServedGeneration(false, null);
    }

    private volatile Supplier<ServedGeneration> servedGenerationSource;

    /** Feature 442: installs the observe-only served-generation source the trace label reads. */
    public void installServedGenerationSource(Supplier<ServedGeneration> source) {
        this.servedGenerationSource = source;
    }

    /**
     * Feature 442 (FR-004): the generation a trace entry carries.
     *
     * <p>When a project is bound, this is the generation that binding was served from, and {@code null} if it
     * has served nothing. Only while nothing is bound, or no source is installed, does the generation
     * {@code initialize} observed stand in. Like {@link #cachedStatusOrNull()}, it NEVER invokes the status
     * supplier. A source that fails reads as no source, so the trace can never fail a call.
     */
    public String traceGenerationOrNull() {
        try {
            Supplier<ServedGeneration> source = servedGenerationSource;
            ServedGeneration served = source == null ? null : source.get();
            if (served != null && served.bound()) {
                return served.generationId();
            }
        } catch (RuntimeException ignored) {
            // observe-only: fall back to the connect-time label
        }
        RetrievalStatus observed = lastObservedStatus;
        return observed == null ? null : observed.artifactGenerationId();
    }

    /**
     * Connect-time status, or {@code null} when unavailable. Never throws: a supplier that fails is
     * indistinguishable to callers from one that was never installed, because {@code initialize}
     * must succeed either way and both cases must render the same honest "unavailable" text rather
     * than a fabricated state.
     */
    public RetrievalStatus statusOrNull() {
        Supplier<RetrievalStatus> supplier = statusSupplier;
        if (supplier == null) {
            return null;
        }
        try {
            RetrievalStatus computed = supplier.get();
            if (computed != null) {
                lastObservedStatus = computed;
            }
            return computed;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** Feature 179: builds a delivery-decision bound to this gateway's truncator + MADD context. */
    public MaddDeliveryDecision deliveryDecision() {
        return maddContext == null ? null : new MaddDeliveryDecision(maddContext, truncator);
    }

    private record Handler(PluginToolDescriptor descriptor, Function<Map<String, Object>, Object> function) {
    }
}
