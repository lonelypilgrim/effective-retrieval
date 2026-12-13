package contract;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;

/**
 * Feature 386: the supersession check that lets features 384 and 385 keep their byte-identity
 * baselines instead of re-capturing them.
 *
 * <h2>Why not simply re-capture</h2>
 *
 * <p>Because both of those controls say, in their own words, that regenerating the baseline to make
 * a red test green is the failure they exist to prevent. Feature 386 genuinely changes the bytes of
 * three of their fixtures -- each is a query whose expansion list runs far past the 1,024-byte echo
 * budget, so each is outside 386's identity boundary and is clipped by design. Re-capturing would
 * make those entries green, but it would also silently accept any OTHER change that happened to
 * land in the same payload, and the baselines would no longer be pre-feature at all.
 *
 * <p>So instead the difference is checked rather than erased. An entry may differ from its baseline
 * only in the query-expansion hint's token list, and only in the one way 386 is allowed to change
 * it: the retained tokens must be a strict PREFIX of the baseline's, and the reported omitted count
 * must be exactly the number of tokens that prefix left behind. Everything else in the payload is
 * still compared byte for byte. A change of any other kind still fails, which is the whole point.
 */
public final class Feature386Supersession {

    private Feature386Supersession() {
    }

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final String QUERY_EXPANDED = "search.query_expanded";

    /**
     * Returns {@code null} if the difference between {@code expected} and {@code actual} is exactly
     * feature 386's clip, or a description of why it is not.
     */
    public static String explain(String expected, String actual) {
        try {
            JsonNode expectedTree = MAPPER.readTree(expected);
            JsonNode actualTree = MAPPER.readTree(actual);

            List<String> expectedTokens = tokens(expectedTree);
            List<String> actualTokens = tokens(actualTree);
            if (expectedTokens == null || actualTokens == null) {
                return "no query-expansion hint on one side, so this is not a 386 clip";
            }
            if (actualTokens.size() >= expectedTokens.size()) {
                return "386 only ever REMOVES tokens; retained " + actualTokens.size()
                        + " against a baseline of " + expectedTokens.size();
            }
            if (!expectedTokens.subList(0, actualTokens.size()).equals(actualTokens)) {
                return "retained tokens are not a prefix of the baseline's -- 386 drops from the "
                        + "TAIL and never reorders or rewrites a token";
            }
            JsonNode omittedNode = omittedCountNode(actualTree);
            if (omittedNode == null) {
                return "tokens were dropped but no omittedCount was reported";
            }
            if (!omittedNode.isInt()) {
                // asInt() would silently coerce a string "12" to 12, so a type regression on the
                // wire would read as a correct count.
                return "omittedCount is not an integer on the wire: " + omittedNode.getNodeType();
            }
            int omitted = omittedNode.intValue();
            int expectedOmitted = expectedTokens.size() - actualTokens.size();
            if (omitted != expectedOmitted) {
                return "omittedCount " + omitted + " does not reconcile; expected " + expectedOmitted;
            }
            // And nothing else moved. With the one legitimately-changed sub-object neutralised on
            // both sides, the payloads must still be identical -- this is what keeps the control
            // able to catch a change that merely happens to sit in the same response.
            if (!MAPPER.writeValueAsString(neutralised(expectedTree))
                    .equals(MAPPER.writeValueAsString(neutralised(actualTree)))) {
                return "the payload differs OUTSIDE the query-expansion token list";
            }
            return null;
        } catch (Exception ex) {
            return "could not compare as JSON: " + ex;
        }
    }

    private static JsonNode expansionHint(JsonNode payload) {
        JsonNode hints = payload.get("refinementHints");
        if (hints == null || !hints.isArray()) {
            return null;
        }
        for (JsonNode hint : hints) {
            JsonNode reason = hint.get("reason");
            if (reason != null && QUERY_EXPANDED.equals(reason.asText())) {
                return hint;
            }
        }
        return null;
    }

    private static List<String> tokens(JsonNode payload) {
        JsonNode hint = expansionHint(payload);
        if (hint == null) {
            return null;
        }
        JsonNode patch = hint.get("suggestedPatch");
        JsonNode searched = patch == null ? null : patch.get("querySearched");
        if (searched == null || !searched.isArray()) {
            return null;
        }
        List<String> out = new ArrayList<>();
        searched.forEach(node -> out.add(node.asText()));
        return out;
    }

    private static JsonNode omittedCountNode(JsonNode payload) {
        JsonNode hint = expansionHint(payload);
        JsonNode patch = hint == null ? null : hint.get("suggestedPatch");
        return patch == null ? null : patch.get("omittedCount");
    }

    /**
     * A copy with ONLY the two keys feature 386 may change replaced by fixed markers.
     *
     * <p>An earlier version neutralised the whole {@code suggestedPatch} object, which meant any
     * third key added to or removed from that patch -- or any change to such a key's value -- would
     * have passed unnoticed on a superseded fixture. The point of this class is to allow exactly one
     * kind of difference, so it has to neutralise exactly that much and no more.
     */
    private static JsonNode neutralised(JsonNode payload) {
        JsonNode copy = payload.deepCopy();
        JsonNode hint = expansionHint(copy);
        JsonNode patch = hint == null ? null : hint.get("suggestedPatch");
        if (patch instanceof ObjectNode object) {
            if (object.has("querySearched")) {
                object.put("querySearched", "<neutralised: 386 may clip this list>");
            }
            object.remove("omittedCount");
        }
        return copy;
    }
}
