package io.effective.retrieval.index.lucene;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.SearchLiteralFields;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 472 (FR-005a / FR-007, plan D5/D7): the batch read, by exact artifact id, of the stored literal
 * content that {@code Bm25SuppressionPolicy}'s verbatim support reads. The content is the values under
 * {@link SearchLiteralFields#KEYS}, never the identity or structure the BM25 flatten also carries.
 */
class LuceneArtifactSearchLiteralTextsTest {

    private static final Artifact ORDER = member("java.method:com.acme.Orders#find()", "find", "com.acme.Orders",
            fields("select o.customer.customerId", null));
    private static final Artifact REFUND = member("java.method:com.acme.Refunds#run()", "run", "com.acme.Refunds",
            fields(null, "/refund/start"));
    private static final Artifact PLAIN = member("java.method:com.acme.Plain#noop()", "noop", "com.acme.Plain",
            fields(null, null));

    @TempDir
    Path workspace;

    private static Map<String, Object> fields(String bodyLiteral, String annotationValue) {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("packageName", "com.acme");
        fields.put("parameterTypes", List.of("java.util.Date"));
        fields.put("returnType", "java.lang.String");
        if (bodyLiteral != null) {
            fields.put(SearchLiteralFields.BODY_STRING_LITERALS, List.of(bodyLiteral));
        }
        if (annotationValue != null) {
            fields.put(SearchLiteralFields.ANNOTATION_VALUES, List.of(annotationValue));
        }
        return fields;
    }

    /** Java-source shaped: the stored searchableText is the id, so Lucene writes the deferred flatten. */
    private static Artifact member(String id, String name, String containingType, Map<String, Object> fields) {
        return new Artifact(id, "java.method", "app", name, containingType + "#" + name, "summary", id,
                "src/" + name + ".java", fields, "test-fixture", "gen-1",
                List.of(new Evidence("test-fixture", "src/" + name + ".java", 1, 1, name, "fixture",
                        Confidence.EXACT)));
    }

    @Test
    void presentIdsReturnTheirLiteralContentAndMissingIdsAreAbsent() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(ORDER, REFUND), "gen-1");

        Map<String, String> texts = search.literalTexts(
                List.of(ORDER.id(), "java.method:com.acme.Missing#x()", REFUND.id()));

        assertThat(texts).containsOnly(
                Map.entry(ORDER.id(), "select o.customer.customerId"),
                Map.entry(REFUND.id(), "/refund/start"));
    }

    @Test
    void theLiteralContentHoldsNoIdentityOrStructuralWord() {
        // The flatten holds the package, kind, parameter and return types as standalone words; the
        // literal content must not, or those words would become verbatim support (diff gate r1).
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(ORDER), "gen-1");

        String literal = search.literalTexts(List.of(ORDER.id())).get(ORDER.id());

        assertThat(literal).doesNotContain("com.acme").doesNotContain("java.method")
                .doesNotContain("java.util.Date").doesNotContain("java.lang.String").doesNotContain("find");
    }

    @Test
    void anArtifactWithNoLiteralContentIsAbsent() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(ORDER, PLAIN), "gen-1");

        assertThat(search.literalTexts(List.of(ORDER.id(), PLAIN.id()))).containsOnlyKeys(ORDER.id());
    }

    @Test
    void duplicateNullAndBlankIdsAreIgnoredWithoutFailing() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(ORDER, REFUND), "gen-1");

        Map<String, String> texts = search.literalTexts(Arrays.asList(ORDER.id(), null, "", "   ", ORDER.id()));

        assertThat(texts).containsOnly(Map.entry(ORDER.id(), "select o.customer.customerId"));
    }

    @Test
    void onlyBadIdsOrNoIdsGiveAnEmptyMap() {
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(ORDER), "gen-1");

        assertThat(search.literalTexts(Arrays.asList(null, "", " "))).isEmpty();
        assertThat(search.literalTexts(List.of())).isEmpty();
        assertThat(search.literalTexts(null)).isEmpty();
    }

    @Test
    void noIndexGivesAnEmptyMap() {
        assertThat(new LuceneArtifactSearch().literalTexts(List.of(ORDER.id()))).isEmpty();
    }

    @Test
    void theIdMustMatchExactlyNotByNormalizedForm() {
        // getById falls back to ID_NORMALIZED; the batch read deliberately does not (plan D5): candidate
        // rows carry the stored id verbatim, so a near-miss id is a different artifact.
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(ORDER), "gen-1");

        assertThat(search.literalTexts(List.of(ORDER.id().toUpperCase(java.util.Locale.ROOT)))).isEmpty();
        assertThat(search.literalTexts(List.of(" " + ORDER.id() + " "))).containsOnlyKeys(ORDER.id());
    }

    @Test
    void anIdIndexedTwiceDoesNotCrowdOutAnotherRequestedId() {
        // Diff gate r1: a hit limit of the number of requested ids let a duplicate document take the
        // last slot. Both copies precede REFUND in doc order, so a top-2 read would lose REFUND.
        // index() replaces by id; the full-rebuild path appends, so only it can hold a duplicate.
        new LuceneArtifactSearch().indexFullRebuildToWorkspace(workspace, List.of(ORDER, ORDER, REFUND), "gen-1");
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.load(workspace);

        assertThat(search.literalTexts(List.of(ORDER.id(), REFUND.id()))).containsOnlyKeys(ORDER.id(), REFUND.id());
    }

    @Test
    void theLiteralContentSurvivesSaveAndLoad() {
        // ArtifactSearchDocument.fromStoredFields copies an explicit field list (feature 338's warning).
        LuceneArtifactSearch original = new LuceneArtifactSearch();
        original.index(List.of(ORDER, REFUND), "gen-1");
        original.save(workspace);

        LuceneArtifactSearch reloaded = new LuceneArtifactSearch();
        reloaded.load(workspace);

        assertThat(reloaded.literalTexts(List.of(ORDER.id(), REFUND.id())))
                .isEqualTo(original.literalTexts(List.of(ORDER.id(), REFUND.id())))
                .hasSize(2);
    }

    @Test
    void moreIdsThanTheClauseLimitResolveInOneCall() {
        // QueryScaledSiteCensusTest rosters this site as FIXED on the claim that a term set does not count
        // against the engine's clause limit; 1,500 ids exceeds the default limit of 1,024.
        assertThat(org.apache.lucene.search.IndexSearcher.getMaxClauseCount()).isLessThan(1_500);
        List<Artifact> many = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        for (int i = 0; i < 1_500; i++) {
            Artifact a = member("java.method:com.acme.L" + i + "#m()", "m", "com.acme.L" + i,
                    fields("large-" + i, null));
            many.add(a);
            ids.add(a.id());
        }
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(many, "gen-1");

        Map<String, String> texts = search.literalTexts(ids);

        assertThat(texts).hasSize(1_500);
        assertThat(texts.get("java.method:com.acme.L0#m()")).isEqualTo("large-0");
        assertThat(texts.get("java.method:com.acme.L1499#m()")).isEqualTo("large-1499");
    }

    @Test
    void mapValuedLiteralsContributeOnlyTheirValueEntry() {
        // distinctiveStringLiterals is an ordered {value, line} list; the line number is not content.
        Map<String, Object> f = new LinkedHashMap<>();
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("value", "_domainkey.example.org");
        entry.put("line", 12);
        f.put(SearchLiteralFields.DISTINCTIVE_STRING_LITERALS, List.of(entry));
        f.put(SearchLiteralFields.INITIALIZER_VALUE, "\"auth/login\"");
        Artifact dkim = member("java.method:com.acme.Dkim#selector()", "selector", "com.acme.Dkim", f);
        LuceneArtifactSearch search = new LuceneArtifactSearch();
        search.index(List.of(dkim), "gen-1");

        assertThat(search.literalTexts(List.of(dkim.id())).get(dkim.id()))
                .isEqualTo("_domainkey.example.org\n\"auth/login\"");
    }
}
