package io.effective.retrieval.core.runtime.schema;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;

/**
 * Feature 371 — the frozen pre-371 followed-sets of the two RANKING scope consumers, held as committed
 * data rather than as closed {@code Set.of} / {@code LinkedHashMap} literals inside core classes.
 *
 * <p><b>Why this is data and not a decision.</b> Constitution Principle II forbids closed enums of
 * plugin-defined link types in core, and Principle I requires core's default implementations to remain
 * unaware of plugin-specific link types. {@code GraphExpansionReranker} held five namespaced names and
 * {@code RelatedExpansionPolicy} fourteen. Moving them here does not make core "decide" less — it
 * records a decision already made, so the audit test can tell a live policy apart from a frozen
 * compatibility record.
 *
 * <p><b>Lifetime: TEMPORARY.</b> This resource is deleted when {@code semanticGroupExpand}'s default
 * flips to {@code true} — a later feature gated on a harm-capable roster (ROADMAP #223/#231/#238).
 * Clustering's equivalent is a <i>separate</i> file with a <i>permanent</i> lifetime; they were split so
 * that later feature cannot delete both.
 *
 * <p><b>Iteration order is load-bearing.</b> The packet tables are read into {@link LinkedHashMap}s in
 * file order because {@code RelatedExpansionPolicyTest} pins that {@code policy(intent).keySet()
 * .iterator().next()} is {@code calls} — the 173 hash-seed lesson recorded in
 * {@code RelatedExpansionPolicy}'s own javadoc.
 */
public final class RankingScopeBaseline {

    private static final String RESOURCE = "/link-scope-baseline-ranking.json";

    private static final RankingScopeBaseline INSTANCE = load();

    private final Set<String> appendixScope;
    private final Map<String, Integer> packetUnderstand;
    private final Map<String, Integer> packetModify;

    private RankingScopeBaseline(Set<String> appendixScope,
                                 Map<String, Integer> packetUnderstand,
                                 Map<String, Integer> packetModify) {
        this.appendixScope = Collections.unmodifiableSet(appendixScope);
        this.packetUnderstand = Collections.unmodifiableMap(packetUnderstand);
        this.packetModify = Collections.unmodifiableMap(packetModify);
    }

    public static RankingScopeBaseline frozen() {
        return INSTANCE;
    }

    /** The graph appendix's pre-371 followed set, in file order. */
    public Set<String> appendixScope() {
        return appendixScope;
    }

    /** The packet expansion's pre-371 {@code UNDERSTAND} table, in file order. */
    public Map<String, Integer> packetUnderstand() {
        return new LinkedHashMap<>(packetUnderstand);
    }

    /** The packet expansion's pre-371 {@code MODIFY} table, in file order. */
    public Map<String, Integer> packetModify() {
        return new LinkedHashMap<>(packetModify);
    }

    private static RankingScopeBaseline load() {
        JsonNode root = read();
        Set<String> appendix = new LinkedHashSet<>();
        root.path("appendixScope").forEach(n -> appendix.add(n.asText()));
        Map<String, Integer> understand = intMap(root.path("packetUnderstandWeightBp"));
        Map<String, Integer> modify = intMap(root.path("packetModifyWeightBp"));

        // Fail loudly rather than degrade. An empty appendix scope would silently disable graph
        // expansion on the shipped default, and an empty packet table would silently return an
        // unexpanded packet — both plausible-looking results that no downstream assertion
        // distinguishes from "this query has no neighbours".
        if (appendix.isEmpty() || understand.isEmpty() || modify.isEmpty()) {
            throw new IllegalStateException(RESOURCE + " is missing or empty; refusing to serve with an "
                    + "empty ranking scope, which would silently look like a query with no neighbours");
        }
        return new RankingScopeBaseline(appendix, understand, modify);
    }

    private static Map<String, Integer> intMap(JsonNode node) {
        Map<String, Integer> out = new LinkedHashMap<>();
        for (Iterator<Map.Entry<String, JsonNode>> it = node.fields(); it.hasNext(); ) {
            Map.Entry<String, JsonNode> e = it.next();
            out.put(e.getKey(), e.getValue().asInt());
        }
        return out;
    }

    private static JsonNode read() {
        try (InputStream in = RankingScopeBaseline.class.getResourceAsStream(RESOURCE)) {
            if (in == null) {
                throw new IllegalStateException("missing classpath resource " + RESOURCE);
            }
            return new ObjectMapper().readTree(in);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
