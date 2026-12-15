package io.effective.retrieval.core.runtime.service.search;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class CallerRankingTest {
    private static final String GEN = "generation-a";
    private static final String PATH = "src/C.java";
    private static final Map<String,Object> DIRECT = Map.of("invocationForm", "direct",
            "targetPrecision", "exact-member", "targetResolution", "must");
    private static final Artifact TARGET = method("Api#run(int)");
    private static final Artifact TWIN = method("Api#Run(int)");
    private static final Artifact OTHER = method("Noise#caller()");
    private static final Artifact FIRST = method("C#first()");
    private static final Artifact SECOND = method("C#second()");
    private static final Artifact OWNER = node("java.class", "Api", "Api");
    private static final List<Artifact> NODES = List.of(TARGET, TWIN, FIRST, SECOND, OTHER, OWNER);
    private static final List<RankedResult> ROWS = List.of(row(OTHER,1), row(SECOND,2),
            row(TARGET,3), row(FIRST,4), row(SECOND,5));
    private static final Evidence SITE = source(PATH,6,EvidencePrecision.EXACT_RANGE);

    private static Evidence source(String path, int line, EvidencePrecision precision) {
        return new Evidence("java-source", path, line, line, "run(1)", "site", Confidence.INFERRED, precision);
    }

    private static Artifact node(String kind, String name, String qualified) {
        return new Artifact(kind + ":p." + qualified, kind, "m", name, "p." + qualified, name, name,
                PATH, Map.of(), "java-source", "artifacts-1", List.of(source(PATH,1,EvidencePrecision.EXACT_LINE)));
    }

    private static Artifact method(String qualified) {
        return node("java.method", qualified.substring(qualified.indexOf('#')+1,qualified.indexOf('(')),qualified);
    }

    private static RankedResult row(Artifact node, int i) {
        return RankedResult.exact("row-" + i,node.id(),i).withConfidence(Confidence.INFERRED);
    }

    private static Link link(String id, Artifact from, Artifact to, String type,
                             Confidence confidence, String generation, Map<String,Object> fields, Evidence site) {
        return new Link(id,from.id(),to.id(),type,confidence,"test",fields,"java-source",generation,List.of(site));
    }

    private static Link calls(String id, Artifact from, Artifact to) {
        return link(id,from,to,"calls",Confidence.INFERRED,GEN,DIRECT,SITE);
    }

    private static Link declares(Artifact member) {
        return link("owns-"+member.id(),OWNER,member,"declares",Confidence.EXACT,"graph-1",Map.of(),SITE);
    }

    private static CallerRankingTrial trial(Link... links) {
        return new CallerRankingTrial(GEN,NODES,List.of(links));
    }

    @Test
    void directEvidenceMovesEveryOccurrenceWithoutChangingFields() {
        var trial = trial(declares(TARGET),calls("z",FIRST,TARGET),calls("a",FIRST,TARGET),
                calls("b",SECOND,TARGET),calls("reverse",TARGET,OTHER));
        for (String target : List.of("run","run(int)","Api run","p.Api#run(int)","Api","p.Api")) {
            var result = trial.order(target + " callers",GEN,true,ROWS);
            assertThat(result.rows()).containsExactly(ROWS.get(1).withRank(1), ROWS.get(3).withRank(2),
                    ROWS.get(4).withRank(3), ROWS.get(0).withRank(4), ROWS.get(2).withRank(5));
            assertThat(result.witnesses()).containsOnlyKeys(FIRST.id(),SECOND.id());
            assertThat(result.witnesses().get(FIRST.id()).id()).isEqualTo("a");
            assertThat(result.witnesses().get(SECOND.id()).evidence()).containsExactly(SITE);
            assertThat(result.token()).isNotBlank();
            assertThat(trial.order(target + " callers",GEN,true,ROWS)).isEqualTo(result);
        }
    }

    @Test
    void intentAndScopeAreRequired() {
        var trial = trial(calls("proof",FIRST,TARGET));
        for (String q : List.of("run", "run implementations", "run callers now", "unknown callers",
                "Api run callers", "noise run callers", "run() callers", "x".repeat(257)+" callers")) {
            assertThat(trial.order(q,GEN,true,ROWS).rows()).isSameAs(ROWS);
        }
        assertThat(trial.order("run callers",GEN,false,ROWS).rows()).isSameAs(ROWS);
        assertThat(trial.order("run callers","other",true,ROWS).rows()).isSameAs(ROWS);
        assertThat(trial.order("run callers",GEN,true,List.of(ROWS.getFirst())).witnesses()).isEmpty();
        assertThat(trial.order("run callers",GEN,true,ROWS.subList(0,2)).token()).isEmpty();
    }

    @Test
    void ambiguousOverloadOutsideTheResponsePreventsGuesses() {
        var nodes = new ArrayList<>(NODES);
        var overloaded = method("Api#run(long)");
        nodes.add(overloaded);
        var trial = new CallerRankingTrial(GEN,nodes,List.of(declares(TARGET),declares(overloaded),calls("x",FIRST,TARGET)));
        assertThat(trial.order("run callers",GEN,true,ROWS).rows()).isSameAs(ROWS);
        assertThat(trial.order("Api run callers",GEN,true,ROWS).rows()).isSameAs(ROWS);
        assertThat(trial.order("run(int) callers",GEN,true,ROWS).rows().getFirst().artifactId()).isEqualTo(FIRST.id());
        nodes.add(node("java.class","run","run"));
        assertThat(new CallerRankingTrial(GEN,nodes,List.of(calls("x",FIRST,TARGET)))
                .order("run callers",GEN,true,ROWS).rows()).isSameAs(ROWS);
    }

    @Test
    void exactCaseParticipatesInContinuationIdentityWithoutAnAnchor() {
        var trial = trial(calls("x",FIRST,TARGET),calls("y",SECOND,TWIN));
        var one = trial.order("run callers",GEN,true,ROWS);
        var two = trial.order("Run callers",GEN,true,ROWS);
        assertThat(one.rows().getFirst().artifactId()).isEqualTo(FIRST.id());
        assertThat(two.rows().getFirst().artifactId()).isEqualTo(SECOND.id());
        assertThat(one.token()).isNotEmpty().isNotEqualTo(two.token());
        assertThat(one.token()).isNotEqualTo(trial.order("run(int) callers",GEN,true,ROWS).token());
    }

    @Test
    void weakStaleAndReversedLinksCannotJustifyAnyPromotion() {
        List<Link> bad = new ArrayList<>(List.of(calls("inverse",TARGET,FIRST),calls("fallback",FIRST,OWNER),
                link("impl",FIRST,TARGET,"implements",Confidence.EXACT,GEN,DIRECT,SITE),
                link("partial",FIRST,TARGET,"calls",Confidence.INFERRED,GEN,Map.of(),SITE),
                link("weak",FIRST,TARGET,"calls",Confidence.HEURISTIC,GEN,DIRECT,SITE),
                link("stale",FIRST,TARGET,"calls",Confidence.INFERRED,"stale",DIRECT,SITE)));
        for (var entry : Map.of("invocationForm","method-ref","targetResolution","may",
                "targetPrecision","method-chain-receiver").entrySet()) {
            var fields = new HashMap<>(DIRECT);
            fields.put(entry.getKey(),entry.getValue());
            bad.add(link(entry.getKey(),FIRST,TARGET,"calls",Confidence.INFERRED,GEN,fields,SITE));
        }
        for (var e : List.of(source("Other.java",6,EvidencePrecision.EXACT_LINE),
                source(PATH,6,EvidencePrecision.FILE_LEVEL),source(PATH,0,EvidencePrecision.EXACT_RANGE))) {
            bad.add(link("bad",FIRST,TARGET,"calls",Confidence.INFERRED,GEN,DIRECT,e));
        }
        for (var edge : bad) {
            var result = trial(edge).order("run callers",GEN,true,ROWS);
            assertThat(result.rows()).as(edge.id()).isSameAs(ROWS);
            assertThat(result.witnesses()).isEmpty();
        }
    }

    @Test
    void namesakesAcrossOwnersRequireQualifiedSelectionEvenForIdenticalSignatures() {
        var duplicate = node("java.class", "Api", "nested.Api");
        var shadow = method("nested.Api#run(int)");
        var nodes = new ArrayList<>(NODES);
        nodes.addAll(List.of(duplicate, shadow));
        var primary = calls("primary", FIRST, TARGET);
        var secondary = calls("secondary", SECOND, shadow);
        var edges = List.of(declares(TARGET), primary, secondary,
                link("owns-shadow", duplicate, shadow, "declares", Confidence.EXACT, GEN, Map.of(), SITE));
        var trial = new CallerRankingTrial(GEN, nodes, edges);
        for (String query : List.of("Api", "Api#run", "run", "run(int)", "Api run(int)")) {
            var unresolved = trial.order(query + " callers", GEN, true, ROWS);
            assertThat(unresolved.reason()).as(query).isEqualTo("ambiguous");
            assertThat(unresolved.rows()).isSameAs(ROWS);
            assertThat(unresolved.witnesses()).isEmpty();
            assertThat(unresolved.token()).isEmpty();
        }
        var a = trial.order("p.Api#run(int) callers", GEN, true, ROWS);
        var b = trial.order("p.nested.Api run callers", GEN, true, ROWS);
        assertThat(a.subject()).isEqualTo(TARGET.id());
        assertThat(b.subject()).isEqualTo(shadow.id());
        assertThat(a.witnesses()).containsOnlyKeys(FIRST.id()).containsEntry(FIRST.id(), primary);
        assertThat(b.witnesses()).containsOnlyKeys(SECOND.id()).containsEntry(SECOND.id(), secondary);
        assertThat(a.rows().getFirst()).isEqualTo(ROWS.get(3).withRank(1));
        assertThat(b.rows().getFirst()).isEqualTo(ROWS.get(1).withRank(1));
        assertThat(a.token()).isNotEmpty().isNotEqualTo(b.token());
        var reversed = new CallerRankingTrial(GEN, nodes.reversed(), edges.reversed());
        assertThat(reversed.order("p.Api#run(int) callers", GEN, true, ROWS)).isEqualTo(a);
        assertThat(reversed.order("p.nested.Api run callers", GEN, true, ROWS)).isEqualTo(b);
    }

    @Test
    void typeQueriesIncludeDeclaredConstructorsButNeverUndeclaredMethods() {
        var constructor = node("java.constructor", "Api", "Api#Api()");
        var nodes = new ArrayList<>(NODES);
        nodes.add(constructor);
        var creation = calls("new", FIRST, constructor);
        var unrelated = calls("inherited", SECOND, TWIN);
        var edges = List.of(declares(constructor), declares(TARGET), creation, unrelated);
        var trial = new CallerRankingTrial(GEN, nodes, edges);
        var all = trial.order("Api callers", GEN, true, ROWS);
        assertThat(all.subject()).isEqualTo(OWNER.id());
        assertThat(all.rows().getFirst().artifactId()).isEqualTo(FIRST.id());
        assertThat(all.witnesses()).isEqualTo(Map.of(FIRST.id(), creation));
        var exact = trial.order("Api#Api() callers", GEN, true, ROWS);
        assertThat(exact.subject()).isEqualTo(constructor.id());
        assertThat(exact.rows()).isEqualTo(all.rows());
        assertThat(exact.token()).isNotEqualTo(all.token());
        assertThat(trial.order("Api#Run callers", GEN, true, ROWS).reason()).isEqualTo("absent");
        assertThat(trial.order("Api#run callers", GEN, true, ROWS).reason()).isEqualTo("no-match");
        var methodOnly = trial.order("Run callers", GEN, true, ROWS);
        assertThat(methodOnly.witnesses()).isEqualTo(Map.of(SECOND.id(), unrelated));
    }

    @Test
    void ownerResolutionRejectsForeignWeakOrReversedDeclarations() {
        var site = calls("valid", FIRST, TARGET);
        for (Link invalid : List.of(
                link("stale", OWNER, TARGET, "declares", Confidence.EXACT, "old", Map.of(), SITE),
                link("weak", OWNER, TARGET, "declares", Confidence.HEURISTIC, GEN, Map.of(), SITE),
                link("wrong", TARGET, OWNER, "declares", Confidence.EXACT, GEN, Map.of(), SITE),
                link("source", OTHER, TARGET, "declares", Confidence.EXACT, GEN, Map.of(), SITE))) {
            var model = trial(invalid, site);
            var result = model.order("Api run callers", GEN, true, ROWS);
            assertThat(result.reason()).as(invalid.id()).isEqualTo("absent");
            assertThat(result.rows()).isSameAs(ROWS);
            assertThat(result.witnesses()).isEmpty();
            assertThat(model.order("run callers", GEN, true, ROWS).witnesses())
                    .containsEntry(FIRST.id(), site);
        }
    }

    @Test
    void absentOrForeignEndpointsCannotAuthorizeMovements() {
        var foreign = new Artifact(TARGET.id(), TARGET.kind(), TARGET.module(), TARGET.name(),
                TARGET.qualifiedName(), TARGET.summary(), TARGET.searchableText(), PATH,
                Map.of(), TARGET.producer(), "old", TARGET.evidence());
        var site = calls("edge", FIRST, TARGET);
        var links = List.of(site);
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> new CallerRankingTrial(GEN, List.of(FIRST, foreign), links));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> new CallerRankingTrial(GEN, List.of(FIRST, TARGET, TARGET), links));
        var missingCaller = new CallerRankingTrial(GEN, List.of(TARGET), links);
        var missingTarget = new CallerRankingTrial(GEN, List.of(FIRST), links);
        var wrongKind = trial(calls("owner-call", OWNER, TARGET));
        var rows = List.of(ROWS.getFirst(), row(OWNER, 2), row(FIRST, 3));
        for (var model : List.of(missingCaller, missingTarget, wrongKind)) {
            var result = model.order("run callers", GEN, true, rows);
            assertThat(result.rows()).isSameAs(rows);
            assertThat(result.witnesses()).isEmpty();
            assertThat(result.token()).isEmpty();
        }
    }

    @Test
    void combinedFanoutBudgetAndDeclarationDeduplicationApplyPerSubject() {
        var edges = new ArrayList<Link>();
        for (int i = 0; i < 300; i++) edges.add(declares(TARGET));
        edges.add(declares(TWIN));
        for (int i = 0; i < 1024; i++) {
            edges.add(calls("a" + i, FIRST, TARGET));
            edges.add(calls("b" + i, SECOND, TWIN));
        }
        var atLimit = new CallerRankingTrial(GEN, NODES, edges);
        var allowed = atLimit.order("Api callers", GEN, true, ROWS);
        assertThat(allowed.witnesses()).containsOnlyKeys(FIRST.id(), SECOND.id());
        assertThat(allowed.witnesses().get(FIRST.id()).id()).isEqualTo("a0");
        assertThat(allowed.witnesses().get(SECOND.id()).id()).isEqualTo("b0");
        edges.add(calls("overflow", FIRST, TARGET));
        var model = new CallerRankingTrial(GEN, NODES, edges);
        var overflow = model.order("Api callers", GEN, true, ROWS);
        assertThat(overflow.reason()).isEqualTo("fanout");
        assertThat(overflow.rows()).isSameAs(ROWS);
        assertThat(overflow.witnesses()).isEmpty();
        var single = model.order("Api#run callers", GEN, true, ROWS);
        assertThat(single.witnesses()).containsOnlyKeys(FIRST.id());
        assertThat(single.rows().getFirst().artifactId()).isEqualTo(FIRST.id());
        assertThat(atLimit.order("Api callers", GEN, true, ROWS)).isEqualTo(allowed);
    }

    @Test
    void everyShortSequencePreservesOccurrenceOrderAndIsIdempotent() {
        var model = trial(calls("x", FIRST, TARGET), calls("y", SECOND, TARGET));
        var pool = List.of(FIRST, SECOND, OTHER);
        for (int pattern = 0; pattern < 243; pattern++) {
            int code = pattern;
            var input = new ArrayList<RankedResult>();
            for (int rank = 1; rank <= 5; rank++) {
                input.add(row(pool.get(code % 3), rank));
                code /= 3;
            }
            var original = List.copyOf(input);
            var result = model.order("run callers", GEN, true, input);
            assertThat(input).isEqualTo(original);
            var expected = new ArrayList<>(original);
            expected.sort(Comparator.comparing(r -> r.artifactId().equals(OTHER.id())));
            assertThat(result.rows()).hasSameSizeAs(expected);
            for (int i = 0; i < expected.size(); i++) {
                assertThat(result.rows().get(i)).as("pattern %s, offset %s", pattern, i)
                        .isEqualTo(expected.get(i).withRank(i + 1));
            }
            var twice = model.order("run callers", GEN, true, result.rows());
            assertThat(twice.rows()).isSameAs(result.rows());
            assertThat(twice.token()).isEmpty();
            assertThat(twice.witnesses()).isEqualTo(result.witnesses());
        }
    }

    @Test
    void saturationNeverSelectsAnArbitraryPrefix() {
        var edge = calls("proof",FIRST,TARGET);
        var many = new CallerRankingTrial(GEN, NODES, Collections.nCopies(2049,edge));
        assertThat(many.order("run callers",GEN,true,ROWS).rows()).isSameAs(ROWS);
        var atLimit = new CallerRankingTrial(GEN, NODES, Collections.nCopies(2048,edge));
        assertThat(atLimit.order("run callers",GEN,true,ROWS).rows().getFirst().artifactId()).isEqualTo(FIRST.id());
        var rows = new ArrayList<>(Collections.nCopies(4096,ROWS.getFirst()));
        rows.add(ROWS.get(3));
        assertThat(trial(edge).order("run callers",GEN,true,rows).rows()).isSameAs(rows);
        var nodes = new ArrayList<>(NODES);
        var edges = new ArrayList<>(List.of(edge,declares(TARGET)));
        for (int i=0;i<256;i++) {
            var member = method("Api#m" + i + "()");
            nodes.add(member);
            edges.add(declares(member));
        }
        assertThat(new CallerRankingTrial(GEN,nodes,edges).order("Api callers",GEN,true,ROWS).rows()).isSameAs(ROWS);
    }
}
