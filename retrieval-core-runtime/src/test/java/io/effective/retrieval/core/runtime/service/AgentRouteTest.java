package io.effective.retrieval.core.runtime.service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class AgentRouteTest {
    private static final String FIRST = "In this diagram, ";
    private static final String SECOND = "Within the supplied graph, ";
    private static final String NONE = "neither goal is reachable within 3 hops.";
    private static final String ONE = "the unique shortest route takes 1 hop via W1 and uses only exact edges.";
    private static final String THREE = "the unique shortest route takes 3 hops via W1 then W2 then W3 and includes inferred calls.";

    private static List<String> edge(int from, int to, int witness) {
        return List.of("N" + from, "N" + to, "W" + witness, "EXACT");
    }

    private static Map<String,Object> question(List<List<String>> rows) {
        return new HashMap<>(Map.of("generation", "v1", "relation", "calls", "complete", true,
                "start", "N0", "goals", List.of("N9", "N8"), "rows", rows));
    }

    private static Map<String,Object> one() {
        return question(List.of(edge(0,8,1), edge(9,0,2)));
    }

    private static Map<String,Object> three() {
        return question(List.of(edge(2,9,3), edge(0,1,1), edge(8,0,4),
                List.of("N1","N2","W2","INFERRED")));
    }

    // The oracle lists each simple path separately, including paths beyond the first goal.
    private static void enumerate(List<List<String>> rows, String node, Set<String> goals,
            Set<String> used, List<List<String>> path, List<List<List<String>>> hits) {
        if (goals.contains(node)) hits.add(List.copyOf(path));
        if (path.size() == 3) return;
        for (var row : rows) {
            if (!row.get(0).equals(node) || !used.add(row.get(1))) continue;
            path.add(row);
            enumerate(rows, row.get(1), goals, used, path, hits);
            path.removeLast();
            used.remove(row.get(1));
        }
    }

    @Test
    void everyAdmissibleStartAndGoalPairOnFourNodes() {
        int checked = 0;
        var universe = new ArrayList<List<String>>();
        for (int i = 0; i < 4; i++) {
            for (int j = 0; j < 4; j++) {
                if (i != j) universe.add(edge(i,j,universe.size()));
            }
        }
        assertEquals(12, universe.size());
        for (int mask = 0; mask < 4096; mask++) {
            var nodes = new HashSet<String>();
            var rows = new ArrayList<List<String>>();
            for (int i = 0; i < 12; i++) {
                if ((mask & (1 << i)) == 0) continue;
                var row = universe.get(i);
                nodes.add(row.get(0));
                nodes.add(row.get(1));
                rows.add(row);
            }
            for (var start : nodes) {
                for (var a : nodes) {
                    if (start.equals(a)) continue;
                    for (var b : nodes) {
                        if (start.equals(b) || a.compareTo(b) >= 0) continue;
                        var q = question(rows);
                        q.put("start", start);
                        q.put("goals", List.of(b,a));
                        var hits = new ArrayList<List<List<String>>>();
                        enumerate(rows, start, Set.of(a,b), new HashSet<>(Set.of(start)), new ArrayList<>(), hits);
                        int best = hits.stream().mapToInt(List::size).min().orElse(4);
                        hits.removeIf(p -> p.size() != best);
                        var actual = AgentRoute.compute(q);
                        String label = mask + " " + start + " " + a + " " + b;
                        assertEquals(hits.isEmpty() ? "absent" : hits.size() == 1 ? "unique" : "tied",
                                actual.get("status"), label);
                        assertEquals(List.of(a,b), actual.get("goals"), label);
                        assertEquals(start, actual.get("start"), label);
                        if (hits.isEmpty()) assertFalse(actual.containsKey("distance"), label);
                        else assertEquals(best, actual.get("distance"), label);
                        if (hits.size() == 1) assertEquals(hits.getFirst(), actual.get("path"), label);
                        else assertFalse(actual.containsKey("path"), label);
                        checked++;
                    }
                }
            }
        }
        assertEquals(46980, checked);
    }

    @Test
    void threeHopsPreserveConfidenceAndBinding() {
        var actual = AgentRoute.compute(three());
        assertEquals(Map.of("generation","v1","relation","calls","start","N0","goals",List.of("N8","N9"),
                "limit",3,"coverage","supplied","status","unique","distance",3,
                "path",List.of(edge(0,1,1),List.of("N1","N2","W2","INFERRED"),edge(2,9,3)),
                "explanationStatus","unrequested"), actual);
    }

    @Test
    void noLongerRouteOrReverseTraversal() {
        var q = question(List.of(edge(0,1,1),edge(1,2,2),edge(2,3,3),edge(3,8,4),edge(9,0,5)));
        assertEquals(Map.of("generation","v1","relation","calls","start","N0","goals",List.of("N8","N9"),
                "limit",3,"coverage","supplied","status","absent","explanationStatus","unrequested"),
                AgentRoute.compute(q));
        verifyText(q, NONE);
    }

    @Test
    void tiedPrefixPropagatesAcrossSharedSuffix() {
        var rows = new ArrayList<>(List.of(edge(0,1,1),edge(0,2,2),edge(2,3,3),edge(1,3,4),
                edge(3,9,5),edge(8,0,6),edge(0,0,7),edge(3,0,8)));
        var q = question(rows);
        var result = AgentRoute.compute(q);
        assertEquals("tied", result.get("status"));
        assertEquals(3, result.get("distance"));
        assertFalse(result.containsKey("path"));
        Collections.reverse(rows);
        q.put("goals", List.of("N8","N9"));
        assertEquals(result, AgentRoute.compute(q));
        verifyText(q, "multiple shortest routes tie at 3 hops.");
        reject(q, FIRST + "multiple shortest routes tie at 2 hops.");
        reject(q, SECOND + NONE);
        reject(q, FIRST + THREE);
    }

    @Test
    void parallelEdgesRemainDistinctAndDoNotOverruleShorterRoute() {
        var rows = new ArrayList<>(List.of(edge(0,1,1),edge(0,1,2),edge(1,9,3),edge(8,0,4)));
        var q = question(rows);
        verifyText(q, "multiple shortest routes tie at 2 hops.");
        rows.add(edge(0,8,5));
        assertEquals(List.of(edge(0,8,5)), AgentRoute.compute(q).get("path"));
        rows.add(edge(0,9,6));
        verifyText(q, "multiple shortest routes tie at 1 hop.");
        rows.removeLast();
        rows.add(List.of("N0","N8","W6","INFERRED"));
        verifyText(q, "multiple shortest routes tie at 1 hop.");
    }

    @Test
    void inputMutationCannotRewriteEarlierProof() {
        var row = new ArrayList<>(edge(0,8,1));
        var goals = new ArrayList<>(List.of("N9","N8"));
        var q = question(List.of(row,edge(9,0,2)));
        q.put("goals", goals);
        var result = AgentRoute.compute(q);
        row.clear();
        goals.clear();
        assertEquals(AgentRoute.compute(one()), result);
    }

    @Test
    void selfLoopsAndBackEdgesCannotInflateCounts() {
        var q = question(List.of(edge(0,0,1),edge(0,1,2),edge(1,0,3),edge(1,1,4),edge(1,8,5),
                edge(8,9,6),edge(8,8,7)));
        assertEquals(List.of(edge(0,1,2),edge(1,8,5)), AgentRoute.compute(q).get("path"));
        verifyText(q,"the unique shortest route takes 2 hops via W2 then W5 and uses only exact edges.");
    }

    @Test
    void bothPrefixesWorkOnlyWithExactEvidence() {
        verifyText(one(), ONE);
        verifyText(three(), THREE);
        for (var wrong : List.of(THREE.replace("W1","W4"),THREE.replace("W2 then W3","W3 then W2"),
                THREE.replace("3 hops","2 hops"), THREE.replace("includes inferred calls","uses only exact edges"),
                THREE.replace("W1","w1"), THREE.replace(" then ",", "), NONE, ONE)) {
            reject(three(), FIRST + wrong);
        }
        reject(one(), SECOND + ONE.replace("uses only exact edges", "includes inferred calls"));
    }

    private static void verifyText(Map<String,Object> q, String sentence) {
        var proof = AgentRoute.compute(q);
        assertEquals("unrequested", proof.get("explanationStatus"));
        assertFalse(proof.containsKey("explanation"));
        for (var prefix : List.of(FIRST,SECOND)) {
            String text = prefix + sentence;
            var copy = new HashMap<>(q);
            copy.put("explanation", text);
            var expected = new HashMap<>(proof);
            expected.put("explanationStatus","accepted");
            expected.put("explanation", text);
            assertEquals(expected, AgentRoute.compute(copy));
            reject(q, text + " Other claims.");
            reject(q, text + "\n");
            reject(q, " " + text);
            reject(q, text.toUpperCase(java.util.Locale.ROOT));
            reject(q, sentence);
            reject(q, text.substring(0,text.length()-1));
        }
        reject(q, null);
        reject(q, false);
        reject(q, 1);
        reject(q, List.of(FIRST + sentence));
        reject(q, Map.of("text", SECOND + sentence));
    }

    private static void reject(Map<String,Object> q, Object text) {
        var expected = new HashMap<>(AgentRoute.compute(q));
        expected.put("explanationStatus","rejected");
        var copy = new HashMap<>(q);
        copy.put("explanation", text);
        assertEquals(expected, AgentRoute.compute(copy));
    }

    private static void invalid(Map<String,Object> q) {
        var result = AgentRoute.compute(q);
        assertEquals("invalid_request", result.get("error"));
        assertEquals("error", result.get("status"));
        assertEquals(Set.of("status","error","next"),result.keySet());
        assertFalse(result.toString().contains("private"));
    }

    private static void bad(String key, Object value) {
        var q = one();
        q.put(key, value);
        invalid(q);
    }

    @Test
    void requiresCompleteAuthorizedShape() {
        invalid(null);
        for (var key : one().keySet()) {
            var q = one();
            q.remove(key);
            invalid(q);
            bad(key,null);
            bad(key,1);
        }
        bad("private",true);
        bad("complete",false);
        bad("complete","true");
        bad("relation","calledBy");
        for (var token : List.of("", "private/path", " ", "x\n", "x".repeat(129), "é")) bad("generation",token);
        for (var goals : List.of(List.of(),List.of("N8"),List.of("N9","N9"),List.of("N8","N0"),
                List.of("N8","N9","N1"),List.of("N8","N1"),List.of("N8",9))) bad("goals",goals);
        bad("start","N1");
        bad("rows", List.of());
        bad("rows", List.of(edge(0,8,1)));
        bad("rows", List.of(edge(0,8,1),edge(9,0,1)));
    }

    @Test
    void rejectsMalformedRowsBeforeAnswering() {
        for (var row : List.of("private", List.of(), List.of("N9","N0","W2"),
                List.of("N9","N0","W2","EXACT","extra"),List.of("N9","N0","W2","exact"),
                List.of("N9","N0","W2","UNKNOWN"), List.of("N9","N0","W1000","EXACT"),
                List.of("N9","n1","W2","EXACT"),List.of("N9","N1000","W2","EXACT"),
                List.of("N9","N","W2","EXACT"),List.of("N9","N0","W","EXACT"),
                List.of("N9","N0",2,"EXACT"),java.util.Arrays.asList("N9","N0","W2",null))) {
            bad("rows",List.of(edge(0,8,1),edge(9,0,3),row));
        }
    }

    @Test
    void maximumValidDimensionsAndLexicalGoalOrder() {
        var rows = new ArrayList<>(List.of(edge(0,10,999),edge(9,999,998)));
        for (int i = 0; i < 18; i++) rows.add(edge(i,i,i));
        var q = question(rows);
        q.put("generation","v:1.0-_".repeat(18)+"ab");
        q.put("goals",List.of("N9","N10"));
        var result = AgentRoute.compute(q);
        assertEquals(q.get("generation"), result.get("generation"));
        assertEquals(List.of("N10","N9"),result.get("goals"));
        assertEquals(List.of(edge(0,10,999)),result.get("path"));
        rows.add(edge(0,9,997));
        invalid(q);
    }

    @Test
    void renderedEvidenceFollowsTheProofEvenAgainstRowAndAliasOrder() {
        rendered(one(), ONE);
        rendered(three(), THREE);
        rendered(question(List.of(List.of("N1","N9","W1","INFERRED"),
                List.of("N0","N1","W8","INFERRED"),edge(8,0,4))),
                "the unique shortest route takes 2 hops via W8 then W1 and includes inferred calls.");
        rendered(question(List.of(edge(0,1,1),edge(1,9,8),edge(8,0,4))),
                "the unique shortest route takes 2 hops via W1 then W8 and uses only exact edges.");
        rendered(question(List.of(edge(0,9,1),edge(0,8,2))), "multiple shortest routes tie at 1 hop.");
        rendered(question(List.of(edge(9,0,1),edge(8,0,2))), NONE);
    }

    private static void rendered(Map<String,Object> input, String expected) {
        var proof = new HashMap<>(AgentRoute.compute(input));
        proof.put("explanationStatus","rendered");
        proof.put("explanation",FIRST + expected);
        input.put("render",true);
        assertEquals(proof,AgentRoute.compute(input));
    }

    @Test
    void malformedRenderAndOverlappingModesHaveNoProof() {
        for (Object render : java.util.Arrays.asList(null,1,"true",List.of(true),Map.of())) {
            bad("render",render);
        }
        var q = one();
        q.put("render",true);
        q.put("explanation",null);
        invalid(q);
        q.put("explanation",FIRST + ONE);
        invalid(q);
        q.remove("explanation");
        q.put("private",true);
        invalid(q);
        q.remove("private");
        q.put("complete",false);
        invalid(q);
    }
}
