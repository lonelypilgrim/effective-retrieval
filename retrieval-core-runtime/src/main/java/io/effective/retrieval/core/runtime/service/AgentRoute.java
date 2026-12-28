package io.effective.retrieval.core.runtime.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** Bounded directed route proofs over the caller's complete, authorized display. */
public final class AgentRoute {
    private static final int LIMIT = 3;
    private static final Set<String> KEYS = Set.of("generation","relation","start","goals","complete","rows");
    private AgentRoute() {}

    record Route(List<List<String>> path, boolean tied) {
        Route extend(List<String> row) {
            var next = new ArrayList<>(path);
            next.add(row);
            return new Route(List.copyOf(next), tied);
        }

        Route combine(Route other) {
            return new Route(path, true);
        }
    }

    /** All shortest prefixes at a vertex contribute to every shortest continuation. */
    static Route shortest(String start, List<String> goals, List<List<String>> rows) {
        var seen = new HashSet<String>();
        Map<String,Route> level = Map.of(start, new Route(List.of(), false));
        for (int depth = 1; depth <= LIMIT && !level.isEmpty(); depth++) {
            seen.addAll(level.keySet());
            var next = new HashMap<String,Route>();
            for (var row : rows) {
                Route prefix = level.get(row.get(0));
                String target = row.get(1);
                if (prefix != null && !seen.contains(target)) {
                    next.merge(target, prefix.extend(row), Route::combine);
                }
            }
            Route first = next.get(goals.getFirst());
            Route second = next.get(goals.getLast());
            if (first != null) return second == null ? first : first.combine(second);
            if (second != null) return second;
            level = next;
        }
        return null;
    }

    private static String sentence(Route route) {
        if (route == null) return "neither goal is reachable within 3 hops.";
        int size = route.path.size();
        String hops = size == 1 ? "1 hop" : size + " hops";
        if (route.tied) return "multiple shortest routes tie at " + hops + ".";
        String via = route.path.stream().map(row -> row.get(2)).collect(Collectors.joining(" then "));
        boolean inferred = route.path.stream().anyMatch(row -> row.get(3).equals("INFERRED"));
        return "the unique shortest route takes " + hops + " via " + via
                + (inferred ? " and includes inferred calls." : " and uses only exact edges.");
    }

    private static Map<String,Object> invalid() {
        return AgentLookup.error("invalid_request", "Supply a complete bounded call diagram with two goals.");
    }

    /** The generation is opaque. The calling adapter must bind it to current authorized evidence. */
    public static Map<String,Object> compute(Map<String,Object> args) {
        if (args == null || !args.keySet().containsAll(KEYS)
                || !(args.getOrDefault("render",false) instanceof Boolean render)
                || render && args.containsKey("explanation")
                || args.size() != KEYS.size() + (args.containsKey("explanation") ? 1 : 0)
                        + (args.containsKey("render") ? 1 : 0)
                || !(args.get("generation") instanceof String generation)
                || !generation.matches("[A-Za-z0-9._:-]{1,128}")
                || !"calls".equals(args.get("relation")) || !Boolean.TRUE.equals(args.get("complete"))
                || !(args.get("start") instanceof String start)
                || !(args.get("goals") instanceof List<?> pair) || pair.size() != 2
                || !(pair.getFirst() instanceof String a) || !(pair.getLast() instanceof String b)
                || a.equals(b) || start.equals(a) || start.equals(b)
                || !(args.get("rows") instanceof List<?> input) || input.isEmpty() || input.size() > 20) {
            return invalid();
        }
        var nodes = new HashSet<String>();
        var witnesses = new HashSet<String>();
        var rows = new ArrayList<List<String>>();
        for (Object item : input) {
            if (!(item instanceof List<?> row) || row.size() != 4
                    || !(row.get(0) instanceof String from) || !from.matches("N[0-9]{1,3}")
                    || !(row.get(1) instanceof String to) || !to.matches("N[0-9]{1,3}")
                    || !(row.get(2) instanceof String id) || !id.matches("W[0-9]{1,3}") || !witnesses.add(id)
                    || !(row.get(3) instanceof String confidence)
                    || !("EXACT".equals(confidence) || "INFERRED".equals(confidence))) {
                return invalid();
            }
            nodes.add(from);
            nodes.add(to);
            rows.add(List.of(from,to,id,confidence));
        }
        if (!nodes.containsAll(List.of(start,a,b))) return invalid();
        var goals = a.compareTo(b) < 0 ? List.of(a,b) : List.of(b,a);
        Route route = shortest(start, goals, rows);
        var result = new LinkedHashMap<String,Object>();
        result.put("generation", generation);
        result.put("relation", "calls");
        result.put("start", start);
        result.put("goals", goals);
        result.put("limit", LIMIT);
        result.put("coverage", "supplied");
        result.put("status", route == null ? "absent" : route.tied ? "tied" : "unique");
        if (route != null) {
            result.put("distance", route.path.size());
            if (!route.tied) result.put("path", route.path);
        }
        if (render) {
            result.put("explanationStatus", "rendered");
            result.put("explanation", "In this diagram, " + sentence(route));
        } else if (args.containsKey("explanation")) {
            Object text = args.get("explanation");
            String suffix = sentence(route);
            boolean valid = ("In this diagram, " + suffix).equals(text)
                    || ("Within the supplied graph, " + suffix).equals(text);
            result.put("explanationStatus", valid ? "accepted" : "rejected");
            if (valid) result.put("explanation", text);
        } else {
            result.put("explanationStatus", "unrequested");
        }
        return result;
    }
}
