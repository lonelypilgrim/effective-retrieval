package contract;

import io.effective.retrieval.core.api.model.SearchDiagnosticCodes;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Feature 385: shared access to the archived failing-query corpus and to the bound sabotage seam.
 *
 * <p>Selection is deterministic — "the smallest" and "the median by character count, tie-broken by
 * name" — so two tests naming the same query get the same query, and a reader can find it in the
 * archive without running anything.
 */
public final class QueryBoundCorpus {

    private static final String CORPUS = "/fixtures/failing-queries.jsonl";

    /** One archived query: its file name, the site it failed at, and the text. */
    public record Row(String name, String site, String query) {
    }

    private QueryBoundCorpus() {
    }

    public static List<Row> rows() throws IOException {
        List<Row> rows = new ArrayList<>();
        try (InputStream input = QueryBoundCorpus.class.getResourceAsStream(CORPUS)) {
            if (input == null) {
                throw new IOException("the recorded failing-query corpus is missing from the test classpath");
            }
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(input, StandardCharsets.UTF_8))) {
                String line;
                while ((line = reader.readLine()) != null) {
                    if (line.isBlank()) {
                        continue;
                    }
                    Map<?, ?> parsed = new com.fasterxml.jackson.databind.ObjectMapper()
                            .readValue(line, Map.class);
                    rows.add(new Row(String.valueOf(parsed.get("name")),
                            String.valueOf(parsed.get("site")), String.valueOf(parsed.get("query"))));
                }
            }
        }
        return rows;
    }

    /**
     * The two named reproductions, pinned by ARCHIVE KEY rather than by "the smallest" or "the
     * median".
     *
     * <p>Selection by position is not selection: sorting by {@code String.length()} (UTF-16 units)
     * and by Python's {@code len} (code points) disagree on this corpus, so "the smallest automaton
     * failure" named one query in the spec and a different one in the test. A key names the same
     * bytes in both.
     */
    public static final String AUTOMATON_KEY = "autom-23d82495b5ff";

    /** Its measured length, pinned so a corpus swap fails loudly rather than silently. */
    public static final int AUTOMATON_CHARS = 20_270;

    /** The clause-count reproduction, likewise pinned. */
    public static final String CLAUSE_KEY = "clause-7dcc7832bda1";

    /** Its measured length. */
    public static final int CLAUSE_CHARS = 9_939;

    /** One archived query by its key. */
    public static String byKey(String key) throws IOException {
        return rows().stream().filter(r -> r.name().equals(key)).findFirst()
                .orElseThrow(() -> new IllegalStateException("no archived query keyed " + key))
                .query();
    }

    public static List<String> allBoundCodes() {
        return SearchDiagnosticCodes.QUERY_BOUND_CODES;
    }

    /**
     * Disable one bound. Returns whether the request took effect, so a sabotage that names a bound
     * that does not exist fails closed instead of reading as a guard that held.
     */
    public static boolean disable(String reason) {
        try {
            Class<?> bounds = Class.forName("io.effective.retrieval.index.lucene.QueryShapeBounds");
            var method = bounds.getDeclaredMethod("disableForTest", String.class);
            method.setAccessible(true);
            return (boolean) method.invoke(null, reason);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("bound seam unavailable", ex);
        }
    }

    /**
     * How many bounds are still active on this thread.
     *
     * <p>Exists because the anti-vacuity control has to assert that "disable every bound" actually
     * disabled every bound. The seam's first version replaced its set rather than accumulating, so a
     * loop over the family left exactly one bound off and the control passed while asserting the
     * wrong thing.
     */
    public static long enabledCount() {
        try {
            Class<?> bounds = Class.forName("io.effective.retrieval.index.lucene.QueryShapeBounds");
            var method = bounds.getDeclaredMethod("isEnabled", String.class);
            method.setAccessible(true);
            long active = 0;
            for (String code : allBoundCodes()) {
                if ((boolean) method.invoke(null, code)) {
                    active++;
                }
            }
            return active;
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("bound seam unavailable", ex);
        }
    }

    public static void enableAll() {
        try {
            Class<?> bounds = Class.forName("io.effective.retrieval.index.lucene.QueryShapeBounds");
            var method = bounds.getDeclaredMethod("enableAllForTest");
            method.setAccessible(true);
            method.invoke(null);
        } catch (ReflectiveOperationException ex) {
            throw new IllegalStateException("bound seam unavailable", ex);
        }
    }
}
