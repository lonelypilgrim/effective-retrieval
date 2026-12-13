package io.effective.retrieval.core.api.plugin;

import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Feature 529: the part of a crossed link's {@code fields} that graph responses serve as {@code linkFields}.
 *
 * <p>Built from the declarations the link-type registry accepted
 * ({@link LinkTypeSemanticContribution#servedLinkFields()}): link type → ordered keys. Core learns no plugin vocabulary:
 * it serves exactly the keys a plugin declared for a type it owns, in the declared order, and nothing else.
 */
public final class LinkFieldProjection {

    /** No declarations: every link projects to {@code null}. */
    public static final LinkFieldProjection NONE = new LinkFieldProjection(Map.of());

    private final Map<String, List<String>> keysByLinkType;

    private LinkFieldProjection(Map<String, List<String>> keysByLinkType) {
        this.keysByLinkType = keysByLinkType;
    }

    /**
     * A projection over the accepted declarations: link type → the keys served for it, in served order. The map and
     * its lists are copied, so a later change to the caller's map changes nothing.
     */
    public static LinkFieldProjection of(Map<String, List<String>> keysByLinkType) {
        if (keysByLinkType == null || keysByLinkType.isEmpty()) {
            return NONE;
        }
        Map<String, List<String>> copy = new HashMap<>();
        keysByLinkType.forEach((type, keys) -> {
            if (type != null && keys != null && !keys.isEmpty()) {
                copy.put(type, List.copyOf(keys));
            }
        });
        return copy.isEmpty() ? NONE : new LinkFieldProjection(Map.copyOf(copy));
    }

    /**
     * The served fields of {@code link}: an unmodifiable map of the declared keys the link carries with a value, in
     * declared order, or {@code null} when its type declares none or none is present.
     */
    public Map<String, Object> project(Link link) {
        if (link == null) {
            return null;
        }
        List<String> keys = keysByLinkType.get(link.type());
        if (keys == null) {
            return null;
        }
        Map<String, Object> fields = link.fields();
        Map<String, Object> served = null;
        for (String key : keys) {
            Object value = fields.get(key);
            if (value == null || value instanceof String text && text.isBlank()) {
                continue;
            }
            if (served == null) {
                served = new LinkedHashMap<>();
            }
            served.put(key, value instanceof List<?> list ? Collections.unmodifiableList(new ArrayList<>(list))
                    : value);
        }
        return served == null ? null : Collections.unmodifiableMap(served);
    }
}
