package io.effective.retrieval.cli;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 126 T003: unit tests for {@link CliJson} strict-JSON writer.
 *
 * <p>Assertions:
 * <ul>
 *   <li>(a) {@code writeStrict} emits compact JSON byte-equal to
 *       {@code new ObjectMapper().writeValueAsString(payload)} plus exactly one trailing {@code \n}</li>
 *   <li>(b) insertion order of a {@code LinkedHashMap} is preserved</li>
 *   <li>(c) special characters (backslash path, unicode, embedded quote) are escaped and re-parse equal</li>
 *   <li>(d) no pretty-printing / BOM</li>
 * </ul>
 */
class CliJsonTest {

    private static String capture(Object payload) {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        PrintStream ps = new PrintStream(buf, true, StandardCharsets.UTF_8);
        CliJson.writeStrict(ps, payload);
        ps.flush();
        return buf.toString(StandardCharsets.UTF_8);
    }

    // (a) compact bytes + exactly one trailing newline
    @Test
    void writeStrictEmitsCompactJsonPlusExactlyOneTrailingNewline() throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("ok", true);
        payload.put("command", "test");

        String actual = capture(payload);
        String expected = new ObjectMapper().writeValueAsString(payload) + "\n";

        assertThat(actual).isEqualTo(expected);
        assertThat(actual).endsWith("\n");
        // Only one trailing newline — not two
        assertThat(actual).doesNotEndWith("\n\n");
    }

    // (a) byte-equality with default ObjectMapper for a simple string value
    @Test
    void writeStrictIsByteEqualToDefaultObjectMapper() throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("status", "FRESH");
        payload.put("count", 42);

        String actual = capture(payload).stripTrailing(); // strip the trailing \n for comparison
        String expected = new ObjectMapper().writeValueAsString(payload);

        assertThat(actual).isEqualTo(expected);
    }

    // (b) insertion order of LinkedHashMap is preserved in the emitted JSON
    @Test
    void insertionOrderOfLinkedHashMapIsPreservedInOutput() throws Exception {
        LinkedHashMap<String, Object> payload = new LinkedHashMap<>();
        payload.put("z", 1);
        payload.put("a", 2);
        payload.put("m", 3);

        String json = capture(payload).strip();
        int posZ = json.indexOf("\"z\"");
        int posA = json.indexOf("\"a\"");
        int posM = json.indexOf("\"m\"");

        assertThat(posZ).isLessThan(posA);
        assertThat(posA).isLessThan(posM);
    }

    // (c) backslash path is escaped properly and re-parses equal
    @Test
    void backslashPathIsEscapedAndReparsesEqual() throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("path", "C:\\Users\\test\\file.java");

        String json = capture(payload).strip();
        // Must not contain a raw backslash outside escaping
        assertThat(json).contains("\\\\");
        // Re-parse and verify round-trip
        @SuppressWarnings("unchecked")
        Map<String, Object> roundTripped = new ObjectMapper().readValue(json, Map.class);
        assertThat(roundTripped.get("path")).isEqualTo("C:\\Users\\test\\file.java");
    }

    // (c) embedded double-quote is escaped
    @Test
    void embeddedDoubleQuoteIsEscapedAndReparsesEqual() throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("msg", "He said \"hello\"");

        String json = capture(payload).strip();
        assertThat(json).contains("\\\"");
        @SuppressWarnings("unchecked")
        Map<String, Object> roundTripped = new ObjectMapper().readValue(json, Map.class);
        assertThat(roundTripped.get("msg")).isEqualTo("He said \"hello\"");
    }

    // (c) unicode is preserved (or escaped) and re-parses equal
    @Test
    void unicodeCharactersArePreservedAndReparsesEqual() throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("emoji", "élève");  // "élève"

        String json = capture(payload).strip();
        @SuppressWarnings("unchecked")
        Map<String, Object> roundTripped = new ObjectMapper().readValue(json, Map.class);
        assertThat(roundTripped.get("emoji")).isEqualTo("élève");
    }

    // (d) no pretty-printing — no indentation whitespace inside the JSON
    @Test
    void outputIsCompactNotPrettyPrinted() {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("a", Map.of("b", 1));

        String json = capture(payload).strip();
        // Pretty-printed output would have newlines inside the JSON body
        assertThat(json).doesNotContain("\n");
        assertThat(json).doesNotContain("  "); // no multi-space indentation
    }

    // (d) no BOM prefix
    @Test
    void outputHasNoBom() {
        Map<String, Object> payload = Map.of("k", "v");
        byte[] bytes;
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        PrintStream ps = new PrintStream(buf, true, StandardCharsets.UTF_8);
        CliJson.writeStrict(ps, payload);
        ps.flush();
        bytes = buf.toByteArray();
        // UTF-8 BOM is 0xEF 0xBB 0xBF
        assertThat(bytes).hasSizeGreaterThan(0);
        assertThat(bytes[0]).isNotEqualTo((byte) 0xEF);
    }
}
