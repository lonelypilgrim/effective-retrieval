package io.effective.retrieval.plugin.properties;

import io.effective.retrieval.core.api.plugin.sdk.SecretValueRedactor;
import java.io.IOException;
import java.io.StringReader;
import java.util.List;
import java.util.Properties;
import java.util.regex.Pattern;

/** Consume every physical line before exposing a declaration, including malformed protected keys. */
record LogicalProperty(String key, String scrubbed, int lastIndex) {
    // A slash-only prefix leaves the JDK logical buffer empty. The next line can be a comment.
    // Other leading controls are part of the key, so consume its continuations before rejecting it.
    static boolean ignorablePrefix(String line) {
        int start = skipSpace(line, 0);
        if (start == line.length()) return true;
        char first = line.charAt(start);
        return first == '#' || first == '!' || (first == '\\' && start + 1 == line.length());
    }

    static LogicalProperty read(List<String> lines, int start, List<Pattern> patterns) {
        int end = start;
        String physical = lines.get(start);
        StringBuilder logical = new StringBuilder();
        boolean previouslyProtected = false;
        while (true) {
            int from = skipSpace(physical, 0);
            int stop = physical.length();
            int slash = stop;
            while (slash > from && physical.charAt(slash - 1) == '\\') slash--;
            boolean continues = (stop - slash) % 2 != 0;
            // Preserve protection from the original physical-line parser, including multiline tails.
            int equal = physical.indexOf('=');
            int colon = physical.indexOf(':');
            int prior = equal < 0 ? colon : colon < 0 ? equal : Math.min(equal, colon);
            if (prior >= 0 && SecretValueRedactor.isRedactedKey(physical.substring(0, prior).strip(), patterns)) {
                previouslyProtected = true;
            }
            logical.append(physical, from, continues ? stop - 1 : stop);
            if (!continues || end + 1 == lines.size()) break;
            physical = lines.get(++end);
        }
        String text = logical.toString();
        int split = 0;
        while (split < text.length()) {
            char c = text.charAt(split);
            if (c == '=' || c == ':' || space(c)) break;
            split += c == '\\' && split + 1 < text.length() ? 2 : 1;
        }
        String rawKey = text.substring(0, split);
        String key = decodeKey(rawKey);
        // Keep the InputStream Properties mapping of bytes 0x80–0x9f in existing keys.
        // Bound UTF-8 terms with ample room for the artifact ID, summary and derived fields.
        // An escaped separator can move an old protected value into the new key itself.
        if (key.isBlank() || key.length() > 8192 || key.chars().anyMatch(c -> c < 0x20 || c == 0x7f)
                || (previouslyProtected && (rawKey.contains("=") || rawKey.contains(":")))) {
            return new LogicalProperty("", "", end);
        }
        int value = skipSpace(text, split);
        if (value < text.length() && (text.charAt(value) == '=' || text.charAt(value) == ':')) value++;
        String content = text.substring(value).strip();
        String safe = !content.isEmpty() && (previouslyProtected
                || (!rawKey.equals(key) && SecretValueRedactor.isRedactedKey(rawKey, patterns)))
                ? SecretValueRedactor.REDACTED : SecretValueRedactor.scrub(key, content, patterns);
        return new LogicalProperty(key, safe, end);
    }

    private static int skipSpace(String line, int from) {
        while (from < line.length() && space(line.charAt(from))) from++;
        return from;
    }

    private static boolean space(char c) {
        return c == ' ' || c == '\t' || c == '\f';
    }

    private static String decodeKey(String raw) {
        if (raw.indexOf('\\') < 0) return raw;
        var parsed = new Properties();
        try {
            parsed.load(new StringReader(raw + "="));
            return parsed.size() == 1 ? parsed.stringPropertyNames().iterator().next() : "";
        } catch (IllegalArgumentException | IOException invalid) {
            return "";
        }
    }
}
