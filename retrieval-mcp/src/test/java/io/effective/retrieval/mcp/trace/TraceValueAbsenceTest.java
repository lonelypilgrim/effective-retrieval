package io.effective.retrieval.mcp.trace;

import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Feature 370 (SC-007, FR-013): no argument value appears anywhere in a record.
 *
 * <p>"Anywhere" is the whole test. A fixture that only plants identifiers in string VALUES would
 * green an implementation that happily writes them as nested object keys, as undeclared top-level
 * key names, or into the filename -- three places a reader would never think to check and where
 * caller-controlled text is just as sensitive.
 */
class TraceValueAbsenceTest {

    private static final String SECRET_IDENTIFIER = "zzTopSecretSymbolName";
    private static final String SECRET_PATH = "src/main/java/com/acme/ZzSecretService.java";

    private static void assertAbsent(TraceServerFixture.Run run) throws Exception {
        String raw = run.rawRecord();
        assertThat(raw).isNotEmpty();
        assertThat(raw).doesNotContain(SECRET_IDENTIFIER);
        assertThat(raw).doesNotContain(SECRET_PATH);
        assertThat(raw).doesNotContain("ZzSecretService");
        assertThat(run.recordFile().getFileName().toString())
                .doesNotContain(SECRET_IDENTIFIER)
                .doesNotContain("ZzSecretService");
    }

    @Test
    void anIdentifierPassedAsAStringValueIsNeverRecorded(@TempDir Path dir) throws Exception {
        TraceServerFixture.Run run = TraceServerFixture.traced(dir,
                TraceServerFixture.call(1, "search_source", "{\"query\":\"" + SECRET_IDENTIFIER + "\"}"));

        assertAbsent(run);
    }

    @Test
    void aPathPassedAsAStringValueIsNeverRecorded(@TempDir Path dir) throws Exception {
        TraceServerFixture.Run run = TraceServerFixture.traced(dir,
                TraceServerFixture.call(1, "search_source",
                        "{\"query\":\"x\",\"pathPrefix\":\"" + SECRET_PATH + "\"}"));

        assertAbsent(run);
    }

    @Test
    void anIdentifierUsedAsANestedObjectKeyIsNeverRecorded(@TempDir Path dir) throws Exception {
        TraceServerFixture.Run run = TraceServerFixture.traced(dir,
                TraceServerFixture.call(1, "search_source",
                        "{\"query\":\"x\",\"include\":{\"" + SECRET_IDENTIFIER + "\":1}}"));

        assertAbsent(run);
    }

    @Test
    void aPathUsedAsAnUndeclaredTopLevelKeyNameIsNeverRecorded(@TempDir Path dir) throws Exception {
        TraceServerFixture.Run run = TraceServerFixture.traced(dir,
                TraceServerFixture.call(1, "search_source",
                        "{\"query\":\"x\",\"" + SECRET_PATH + "\":1}"));

        assertAbsent(run);
    }

    @Test
    void deeplyNestedSecretsAreStillAbsent(@TempDir Path dir) throws Exception {
        TraceServerFixture.Run run = TraceServerFixture.traced(dir,
                TraceServerFixture.call(1, "search_source",
                        "{\"query\":\"x\",\"include\":{\"a\":{\"b\":{\"c\":\"" + SECRET_IDENTIFIER + "\"}}}}"));

        assertAbsent(run);
    }

    @Test
    void secretsInAnArrayAreStillAbsent(@TempDir Path dir) throws Exception {
        TraceServerFixture.Run run = TraceServerFixture.traced(dir,
                TraceServerFixture.call(1, "search_source",
                        "{\"query\":\"x\",\"include\":[\"" + SECRET_PATH + "\"]}"));

        assertAbsent(run);
    }

    @Test
    void theRecordStillCarriesUsefulShapeWhileOmittingEveryValue(@TempDir Path dir) throws Exception {
        // Absence is only worth anything if the record is still informative. This is the guard on
        // the guard: an implementation that recorded nothing at all would pass every test above.
        TraceServerFixture.Run run = TraceServerFixture.traced(dir,
                TraceServerFixture.call(1, "search_source",
                        "{\"query\":\"" + SECRET_IDENTIFIER + "\",\"maxResults\":5}"));

        assertAbsent(run);
        var entry = run.entries().get(0);
        assertThat(entry.path("shape").path("params").path("query").asText()).isEqualTo("string");
        assertThat(entry.path("shape").path("params").path("maxResults").asText()).isEqualTo("number");
        assertThat(entry.path("predicates").path("query").path("matchesIdentifierGrammar").asBoolean())
                .isTrue();
        assertThat(entry.path("digest").asText()).matches("[0-9a-f]{32}");
    }

    @Test
    void aSecretAppearingInSeveralPlacesAtOnceIsAbsentFromAllOfThem(@TempDir Path dir) throws Exception {
        TraceServerFixture.Run run = TraceServerFixture.traced(dir,
                TraceServerFixture.call(1, "search_source",
                        "{\"query\":\"" + SECRET_IDENTIFIER + "\","
                                + "\"pathPrefix\":\"" + SECRET_PATH + "\","
                                + "\"include\":{\"" + SECRET_IDENTIFIER + "\":[\"" + SECRET_PATH + "\"]},"
                                + "\"" + SECRET_IDENTIFIER + "\":true}"));

        assertAbsent(run);
        List<String> lines = run.recordLines();
        assertThat(lines).hasSize(2);
    }
}
