package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.SearchLiteralFields;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.lucene.search.BooleanQuery;
import org.junit.jupiter.api.Test;

/**
 * Feature 480 (FR-001, FR-002, FR-005): the lead-line clause weights and the rare-literal nomination and
 * confirmation, on a fixture index whose members carry body string literals (feature 470's field).
 */
class IssueQuerySignalsTest {

    private static Artifact member(String type, String name, String pkg, String... literals) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("packageName", pkg);
        fields.put("returnType", "void");
        if (literals.length > 0) {
            fields.put(SearchLiteralFields.BODY_STRING_LITERALS, List.of(literals));
        }
        String id = "java.method:" + pkg + "." + type + "#" + name + "()";
        return new Artifact(id, "java.method", "app", name, pkg + "." + type + "#" + name, "summary", id,
                "src/" + type + ".java", fields, "test-fixture", "gen-1",
                List.of(new Evidence("test-fixture", "src/" + type + ".java", 1, 1, name, "fixture", Confidence.EXACT)));
    }

    private static LuceneArtifactSearch index(Artifact... artifacts) {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(artifacts), "gen-1");
        return search;
    }

    private static List<Artifact> decoys(int n, String... literals) {
        List<Artifact> out = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            out.add(member("Decoy" + i, "run", "com.acme.d" + i, literals));
        }
        return out;
    }

    // ---- FR-001 / FR-002: lead weighting changes boosts, never the clause set

    @Test
    void withNoLeadTokensTheWeightedQueryIsTodaysQuery() {
        SearchSettings.FieldWeights weights = SearchSettings.FieldWeights.DEFAULT;
        List<String> tokens = List.of("camel", "properties", "blueprint");

        BooleanQuery today = LuceneArtifactSearch.buildBm25FieldQuery(tokens, weights);
        BooleanQuery weighted = IssueQuerySignals.leadWeighted(tokens, weights, Set.of(), 3.0);

        assertThat(weighted).isEqualTo(today);
    }

    @Test
    void leadTokensAreBoostedOnAllThreeFieldsAndOthersAreNot() {
        SearchSettings.FieldWeights weights = SearchSettings.FieldWeights.DEFAULT;
        List<String> tokens = List.of("blueprint", "lookup");

        String weighted = IssueQuerySignals.leadWeighted(tokens, weights, Set.of("blueprint"), 2.0).toString();
        String today = LuceneArtifactSearch.buildBm25FieldQuery(tokens, weights).toString();

        assertThat(weighted).contains("headingText:blueprint)^" + (float) (weights.heading() * 2.0))
                .contains("bodyText:blueprint)^" + (float) (weights.body() * 2.0))
                .contains("codeRefsText:blueprint)^" + (float) (weights.codeRefs() * 2.0));
        assertThat(weighted.substring(weighted.indexOf("lookup") - 12))
                .isEqualTo(today.substring(today.indexOf("lookup") - 12));
        assertThat(IssueQuerySignals.leadWeighted(tokens, weights, Set.of("blueprint"), 2.0).clauses())
                .hasSameSizeAs(LuceneArtifactSearch.buildBm25FieldQuery(tokens, weights).clauses());
    }

    // ---- FR-005: nomination by phrase, confirmation by literal content

    @Test
    void aLiteralHeldByOneMemberIsBoostedThere() throws Exception {
        Artifact gold = member("RememberMeParser", "parse", "com.acme.config", "token-validity-seconds");
        List<Artifact> all = new ArrayList<>(decoys(6, "token validity in seconds is set"));
        all.add(gold);
        LuceneArtifactSearch search = index(all.toArray(Artifact[]::new));

        assertThat(search.rareLiteralIdsForTest("Can not parameterize \"token-validity-seconds\"", 5))
                .containsExactly(gold.id());
    }

    @Test
    void aLiteralAboveTheRarityCapIsNotBoosted() throws Exception {
        List<Artifact> all = new ArrayList<>(decoys(6, "read-only"));
        LuceneArtifactSearch search = index(all.toArray(Artifact[]::new));

        assertThat(search.rareLiteralIdsForTest("the read-only flag is ignored", 5)).isEmpty();
        assertThat(search.rareLiteralIdsForTest("the read-only flag is ignored", 6)).hasSize(6);
    }

    @Test
    void aStructuralOnlyMatchIsNeverBoosted() throws Exception {
        // `com.acme.tiny` is this member's package: searchableText flattens it, its literal content does not hold it.
        Artifact structural = member("Tiny", "go", "com.acme.tiny");
        Artifact holder = member("Holder", "x", "com.other", "see com.acme.tiny");
        LuceneArtifactSearch search = index(structural, holder);

        // Precondition (diff gate r1): the phrase DOES nominate the structural member. At a cap of 1 the two
        // nominations exceed it, so the structural member matched and only the verbatim gate can drop it.
        assertThat(search.rareLiteralIdsForTest("see com.acme.tiny for details", 1)).isEmpty();
        assertThat(search.rareLiteralIdsForTest("see com.acme.tiny for details", 5)).containsExactly(holder.id());
    }

    @Test
    void aDottedLiteralBacksOffToTheLongestPrefixThatOccurs() throws Exception {
        Artifact gold = member("AccessIdentity", "define", "com.acme.access", "org.wildfly.security.security-domain");
        LuceneArtifactSearch search = index(gold, member("Other", "x", "com.other", "unrelated"));

        assertThat(search.rareLiteralIdsForTest(
                "capability org.wildfly.security.security-domain.ManagementDomain not found", 5))
                .containsExactly(gold.id());
    }

    @Test
    void aQueryWithNoLiteralCandidateNominatesNothing() throws Exception {
        LuceneArtifactSearch search = index(member("A", "a", "com.acme", "token-validity-seconds"));

        assertThat(search.rareLiteralIdsForTest("remember me token validity seconds", 5)).isEmpty();
    }

    // ---- FR-009: the shipped constants, and no experiment override left anywhere

    @Test
    void theShippedStrengthsAreTheGridsChoice() {
        assertThat(IssueQuerySignals.LEAD_BOOST).isEqualTo(2.0);
        assertThat(IssueQuerySignals.LITERAL_FRACTION).isEqualTo(0.5);
        assertThat(IssueQuerySignals.RARE_LITERAL_MAX_DOCS).isEqualTo(5);
    }

    @Test
    void noMainSourceReadsAnExperimentOverride() throws Exception {
        java.nio.file.Path here = java.nio.file.Path.of("").toAbsolutePath();
        List<java.nio.file.Path> roots = List.of(here.resolve("src/main/java"),
                here.resolveSibling("retrieval-core-runtime").resolve("src/main/java"),
                here.resolveSibling("retrieval-core-api").resolve("src/main/java"));
        List<String> offenders = new ArrayList<>();
        int scanned = 0;
        for (java.nio.file.Path root : roots) {
            assertThat(root).isDirectory();
            try (var files = java.nio.file.Files.walk(root)) {
                for (java.nio.file.Path file : files.filter(f -> f.toString().endsWith(".java")).toList()) {
                    scanned++;
                    if (java.nio.file.Files.readString(file).contains("er480.")) {
                        offenders.add(here.relativize(file).toString());
                    }
                }
            }
        }
        assertThat(scanned).isGreaterThan(100);
        assertThat(offenders).isEmpty();
    }
}
