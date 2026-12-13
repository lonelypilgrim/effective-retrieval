package io.effective.retrieval.plugin.liquibase;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Feature 106: the Liquibase library discards XML source line numbers (its model exposes no line accessor),
 * but the constitution requires 1-based evidence lines when the source can reasonably provide them. This
 * locator deterministically finds the 1-based line of a {@code <changeSet>} or {@code <createTable>} element
 * in the raw changelog text by matching the element name and a distinguishing attribute. It is evidence
 * precision only: a miss falls back to line 1 (the file-level location), never an invented line.
 */
final class ChangelogLineLocator {
    private final String text;

    ChangelogLineLocator(String changelogText) {
        this.text = changelogText == null ? "" : changelogText;
    }

    /** 1-based line of {@code <changeSet>} whose id/author match, or 1 when not locatable. */
    int changeSetLine(String id, String author) {
        // Match a <changeSet ...> opening tag whose attribute set contains both id="..." and author="...",
        // in either attribute order. Quote char may be ' or ".
        Pattern open = Pattern.compile("<\\s*changeSet\\b[^>]*", Pattern.CASE_INSENSITIVE);
        Matcher m = open.matcher(text);
        while (m.find()) {
            String tag = m.group();
            if (attributeEquals(tag, "id", id) && attributeEquals(tag, "author", author)) {
                return lineOf(m.start());
            }
        }
        return 1;
    }

    /** 1-based line of a {@code <createTable tableName="...">} at or after {@code fromLine}, or fromLine. */
    int createTableLine(String tableName, int fromLine) {
        int fromOffset = offsetOfLine(fromLine);
        Pattern open = Pattern.compile("<\\s*createTable\\b[^>]*", Pattern.CASE_INSENSITIVE);
        Matcher m = open.matcher(text);
        while (m.find()) {
            if (m.start() < fromOffset) {
                continue;
            }
            if (attributeEquals(m.group(), "tableName", tableName)) {
                return lineOf(m.start());
            }
        }
        return Math.max(1, fromLine);
    }

    private static boolean attributeEquals(String tag, String name, String value) {
        if (value == null) {
            return false;
        }
        Matcher attr = Pattern.compile("\\b" + Pattern.quote(name) + "\\s*=\\s*([\"'])(.*?)\\1",
                Pattern.CASE_INSENSITIVE).matcher(tag);
        while (attr.find()) {
            if (value.equals(attr.group(2))) {
                return true;
            }
        }
        return false;
    }

    private int lineOf(int offset) {
        int line = 1;
        int limit = Math.min(offset, text.length());
        for (int i = 0; i < limit; i++) {
            if (text.charAt(i) == '\n') {
                line++;
            }
        }
        return line;
    }

    private int offsetOfLine(int line) {
        if (line <= 1) {
            return 0;
        }
        int current = 1;
        for (int i = 0; i < text.length(); i++) {
            if (text.charAt(i) == '\n') {
                current++;
                if (current == line) {
                    return i + 1;
                }
            }
        }
        return text.length();
    }
}
