package io.effective.retrieval.core.runtime.impact.diff;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Feature 531 (plan D5): parses {@code git diff --unified=0 -M} output into per-file hunks. Pure. */
public final class UnifiedDiffParser {

    /** How a changed file can be read. {@code TEXT} files carry hunks; the others never do. */
    public enum Kind { TEXT, BINARY, SUBMODULE, MODE_ONLY }

    /** One hunk header {@code @@ -oldStart,oldCount +newStart,newCount @@} (a count of 0 is a zero-width point). */
    public record Hunk(int oldStart, int oldCount, int newStart, int newCount) {
    }

    /** One changed file: its base-side and head-side paths ({@code null} when added / deleted), kind and hunks. */
    public record FileDiff(String oldPath, String newPath, Kind kind, List<Hunk> hunks) {
        public FileDiff {
            hunks = List.copyOf(hunks);
        }
    }

    private UnifiedDiffParser() {
    }

    private static final Pattern HUNK = Pattern.compile("^@@ -(\\d+)(?:,(\\d+))? \\+(\\d+)(?:,(\\d+))? @@.*", Pattern.DOTALL);
    private static final String SUBMODULE_MODE = "160000";

    /**
     * Parses the whole diff. Content lines are consumed by the hunk counts, so a content line that looks like a
     * header is never read as one.
     */
    public static List<FileDiff> parse(String diffText) {
        List<FileDiff> files = new ArrayList<>();
        String[] lines = diffText.split("\n", -1);
        Builder current = null;
        int i = 0;
        while (i < lines.length) {
            String line = lines[i++];
            if (line.startsWith("diff --git ")) {
                if (current != null) {
                    files.add(current.build());
                }
                current = new Builder(line.substring("diff --git ".length()));
                continue;
            }
            if (current == null) {
                continue;
            }
            Matcher hunk = HUNK.matcher(line);
            if (hunk.matches()) {
                Hunk parsed = new Hunk(Integer.parseInt(hunk.group(1)), count(hunk.group(2)),
                        Integer.parseInt(hunk.group(3)), count(hunk.group(4)));
                current.hunks.add(parsed);
                int remaining = parsed.oldCount() + parsed.newCount();
                while (i < lines.length && (remaining > 0 || lines[i].startsWith("\\"))) {
                    if (!lines[i].startsWith("\\")) {
                        remaining--;
                    }
                    i++;
                }
                continue;
            }
            current.header(line);
        }
        if (current != null) {
            files.add(current.build());
        }
        return List.copyOf(files);
    }

    private static int count(String group) {
        return group == null ? 1 : Integer.parseInt(group);
    }

    private static final class Builder {
        private final String gitLine;
        private String oldPath;
        private String newPath;
        private boolean oldSet;
        private boolean newSet;
        private boolean added;
        private boolean deleted;
        private boolean modeChange;
        private boolean binary;
        private boolean submodule;
        private final List<Hunk> hunks = new ArrayList<>();

        Builder(String gitLine) {
            this.gitLine = gitLine;
        }

        void header(String line) {
            if (line.startsWith("new file mode ")) {
                added = true;
                submodule |= line.endsWith(SUBMODULE_MODE);
            } else if (line.startsWith("deleted file mode ")) {
                deleted = true;
                submodule |= line.endsWith(SUBMODULE_MODE);
            } else if (line.startsWith("old mode ") || line.startsWith("new mode ")) {
                modeChange = true;
            } else if (line.startsWith("index ")) {
                submodule |= line.endsWith(" " + SUBMODULE_MODE);
            } else if (line.startsWith("rename from ") || line.startsWith("copy from ")) {
                setOld(unquote(line.substring(line.indexOf(" from ") + 6)));
            } else if (line.startsWith("rename to ") || line.startsWith("copy to ")) {
                setNew(unquote(line.substring(line.indexOf(" to ") + 4)));
            } else if (line.startsWith("Binary files ") && line.endsWith(" differ")) {
                binary = true;
            } else if (line.startsWith("--- ")) {
                setOld(side(line.substring(4), "a/"));
            } else if (line.startsWith("+++ ")) {
                setNew(side(line.substring(4), "b/"));
            }
        }

        private void setOld(String path) {
            oldPath = path;
            oldSet = true;
        }

        private void setNew(String path) {
            newPath = path;
            newSet = true;
        }

        FileDiff build() {
            if (!oldSet || !newSet) {
                String[] fromHeader = gitHeaderPaths(gitLine);
                if (!oldSet) {
                    oldPath = fromHeader[0];
                }
                if (!newSet) {
                    newPath = fromHeader[1];
                }
            }
            if (added) {
                oldPath = null;
            }
            if (deleted) {
                newPath = null;
            }
            Kind kind;
            if (binary) {
                kind = Kind.BINARY;
            } else if (submodule) {
                kind = Kind.SUBMODULE;
            } else if (modeChange && hunks.isEmpty() && java.util.Objects.equals(oldPath, newPath)) {
                kind = Kind.MODE_ONLY;
            } else {
                kind = Kind.TEXT;
            }
            return new FileDiff(oldPath, newPath, kind, kind == Kind.TEXT ? hunks : List.of());
        }
    }

    /** A {@code ---}/{@code +++} path: {@code /dev/null} is no side; otherwise the prefix is stripped. */
    private static String side(String raw, String prefix) {
        String path = unquote(stripTimestamp(raw));
        if ("/dev/null".equals(path)) {
            return null;
        }
        return path.startsWith(prefix) ? path.substring(prefix.length()) : path;
    }

    private static String stripTimestamp(String raw) {
        int tab = raw.indexOf('\t');
        return tab >= 0 && !raw.startsWith("\"") ? raw.substring(0, tab) : raw;
    }

    /**
     * The two paths of {@code diff --git a/X b/Y}. Quoted paths are read as C strings; an unquoted line with spaces is
     * split in the middle when both sides name the same path, else at the last {@code " b/"}.
     */
    static String[] gitHeaderPaths(String rest) {
        if (rest.startsWith("\"")) {
            int end = closingQuote(rest, 0);
            String a = unquote(rest.substring(0, end + 1));
            String b = unquote(rest.substring(end + 1).trim());
            return new String[] {strip(a, "a/"), strip(b, "b/")};
        }
        if (rest.endsWith("\"")) {
            int start = rest.lastIndexOf(" \"");
            return new String[] {strip(rest.substring(0, start), "a/"), strip(unquote(rest.substring(start + 1)), "b/")};
        }
        int length = rest.length();
        if ((length - 1) % 2 == 0) {
            int half = (length - 1) / 2;
            String a = rest.substring(0, half);
            String b = rest.substring(half + 1);
            if (rest.charAt(half) == ' ' && a.length() > 2 && a.substring(2).equals(b.length() > 2 ? b.substring(2) : null)) {
                return new String[] {strip(a, "a/"), strip(b, "b/")};
            }
        }
        int split = rest.lastIndexOf(" b/");
        if (split < 0) {
            split = rest.indexOf(' ');
        }
        return split < 0 ? new String[] {rest, rest}
                : new String[] {strip(rest.substring(0, split), "a/"), strip(rest.substring(split + 1), "b/")};
    }

    private static String strip(String path, String prefix) {
        return path.startsWith(prefix) ? path.substring(prefix.length()) : path;
    }

    private static int closingQuote(String text, int open) {
        for (int i = open + 1; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\\') {
                i++;
            } else if (c == '"') {
                return i;
            }
        }
        return text.length() - 1;
    }

    /** Git's C-style quoting: {@code "..."} with backslash escapes and octal bytes (UTF-8). Unquoted text is kept. */
    static String unquote(String text) {
        if (text.length() < 2 || text.charAt(0) != '"' || text.charAt(text.length() - 1) != '"') {
            return text;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (int i = 1; i < text.length() - 1; i++) {
            char c = text.charAt(i);
            if (c != '\\' || i + 1 >= text.length() - 1) {
                byte[] bytes = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
                out.write(bytes, 0, bytes.length);
                continue;
            }
            char e = text.charAt(++i);
            switch (e) {
                case 'n' -> out.write('\n');
                case 't' -> out.write('\t');
                case 'r' -> out.write('\r');
                case 'a' -> out.write(7);
                case 'b' -> out.write('\b');
                case 'f' -> out.write('\f');
                case 'v' -> out.write(11);
                default -> {
                    if (e >= '0' && e <= '7' && i + 2 < text.length() - 1) {
                        out.write(Integer.parseInt(text.substring(i, i + 3), 8));
                        i += 2;
                    } else {
                        out.write(e);
                    }
                }
            }
        }
        return out.toString(StandardCharsets.UTF_8);
    }
}
