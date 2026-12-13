package io.effective.retrieval.core.api.model;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;

public record DatabaseIdentifierComponent(
        Kind kind,
        String original,
        String normalized
) {
    public static final String MISSING_TOKEN = "@missing";

    public enum Kind {
        KNOWN_UNQUOTED,
        KNOWN_QUOTED,
        MISSING
    }

    public DatabaseIdentifierComponent {
        kind = Objects.requireNonNull(kind, "kind");
        original = original == null ? "" : original.trim();
        normalized = normalized == null ? "" : normalized.trim();
        if (kind == Kind.MISSING) {
            original = "";
            normalized = "";
        } else if (original.isBlank() || normalized.isBlank()) {
            throw new IllegalArgumentException("identifier is required");
        }
    }

    public static DatabaseIdentifierComponent unquoted(String value) {
        String original = requireIdentifier(value);
        return new DatabaseIdentifierComponent(Kind.KNOWN_UNQUOTED, original, original.toUpperCase(Locale.ROOT));
    }

    public static DatabaseIdentifierComponent quoted(String value) {
        String original = requireIdentifier(value);
        return new DatabaseIdentifierComponent(Kind.KNOWN_QUOTED, original, original);
    }

    public static DatabaseIdentifierComponent fromRaw(String value) {
        String original = requireIdentifier(value);
        if (original.length() >= 2 && original.startsWith("\"") && original.endsWith("\"")) {
            return quoted(original.substring(1, original.length() - 1));
        }
        if (original.length() >= 2 && original.startsWith("`") && original.endsWith("`")) {
            return quoted(original.substring(1, original.length() - 1));
        }
        if (original.length() >= 2 && original.startsWith("[") && original.endsWith("]")) {
            return quoted(original.substring(1, original.length() - 1));
        }
        return unquoted(original);
    }

    public static DatabaseIdentifierComponent missing() {
        return new DatabaseIdentifierComponent(Kind.MISSING, "", "");
    }

    public static DatabaseIdentifierComponent parse(String encoded) {
        String value = Objects.requireNonNull(encoded, "encoded").trim();
        if (MISSING_TOKEN.equals(value)) {
            return missing();
        }
        if (value.startsWith("u:")) {
            String decoded = decode(value.substring(2));
            return new DatabaseIdentifierComponent(Kind.KNOWN_UNQUOTED, decoded, decoded);
        }
        if (value.startsWith("q:")) {
            return quoted(decode(value.substring(2)));
        }
        throw new IllegalArgumentException("database identifier component has unknown encoding: " + encoded);
    }

    public boolean quoted() {
        return kind == Kind.KNOWN_QUOTED;
    }

    public boolean isMissing() {
        return kind == Kind.MISSING;
    }

    public String encoded() {
        return switch (kind) {
            case MISSING -> MISSING_TOKEN;
            case KNOWN_UNQUOTED -> "u:" + encode(normalized);
            case KNOWN_QUOTED -> "q:" + encode(original);
        };
    }

    private static String requireIdentifier(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("identifier is required");
        }
        return value.trim();
    }

    private static String encode(String value) {
        StringBuilder encoded = new StringBuilder();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '%' || c == ';' || c == '=' || c == ':') {
                encoded.append('%').append(HexFormat.of().toHexDigits((byte) c).toUpperCase(Locale.ROOT));
            } else {
                encoded.append(c);
            }
        }
        return encoded.toString();
    }

    private static String decode(String value) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c == '%') {
                if (i + 2 >= value.length()) {
                    throw new IllegalArgumentException("invalid percent escape in database identifier component");
                }
                bytes.write(Integer.parseInt(value.substring(i + 1, i + 3), 16));
                i += 2;
            } else {
                byte[] raw = String.valueOf(c).getBytes(StandardCharsets.UTF_8);
                for (byte b : raw) {
                    bytes.write(b);
                }
            }
        }
        return bytes.toString(StandardCharsets.UTF_8);
    }
}
