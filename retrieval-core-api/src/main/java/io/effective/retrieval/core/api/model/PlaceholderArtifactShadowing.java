package io.effective.retrieval.core.api.model;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 348 — a synthesised placeholder loses to a real declaration of the same qualified name.
 *
 * <h2>The rule, and why it is generic</h2>
 *
 * An artifact that declares <b>no source location of its own</b> is a placeholder: it stands for
 * something the index has a name for and no declaration of. When another artifact in the same union
 * carries that same {@code qualifiedName} AND a source location, the placeholder is describing a
 * thing the index now actually holds, and keeping both would make the graph assert that one name is
 * two nodes.
 *
 * <p>Core names no kind here — the rule is a property of the artifact model. It is also inert for
 * everything that shipped before feature 348: across five indexed corpora and 273,000 artifacts,
 * <b>zero</b> artifacts had a blank source location, so no pair could ever have matched.
 *
 * <h2>Why it is not merely tidiness</h2>
 *
 * Without it, feature 163's bounded-relink oracle fails, and it is right to. That oracle asserts the
 * central guarantee of the incremental path: a bounded relink produces the same artifact id set as a
 * full rebuild. A placeholder minted while a type was absent is attributed to the file that
 * <i>referenced</i> it, and a later edit that ADDS the real type elsewhere never re-extracts the
 * referencing file — so a full rebuild drops the placeholder and an incremental run keeps it. That
 * is a wrong graph, not a stale one, and it is the residual this filter removes rather than
 * documents.
 *
 * <p>Applied to the union BEFORE id-dedup, so the placeholder never reaches the snapshot, the fact
 * cache, or the link-extraction pass that would otherwise mint edges into it.
 */
public final class PlaceholderArtifactShadowing {

    private PlaceholderArtifactShadowing() {
    }

    /**
     * Drop every source-less artifact whose qualified name is also carried by a source-bearing one.
     * Returns the input unchanged when nothing is shadowed, so the common case allocates nothing.
     */
    public static List<Artifact> dropShadowedPlaceholders(List<Artifact> artifacts) {
        if (artifacts == null || artifacts.isEmpty()) {
            return artifacts == null ? List.of() : artifacts;
        }
        boolean anyPlaceholder = false;
        for (Artifact artifact : artifacts) {
            if (!hasSourceLocation(artifact) && artifact.qualifiedName() != null
                    && !artifact.qualifiedName().isBlank()) {
                anyPlaceholder = true;
                break;
            }
        }
        if (!anyPlaceholder) {
            return artifacts;
        }
        Map<String, Set<String>> declaredNames = declaredNames(artifacts);
        List<Artifact> kept = new ArrayList<>(artifacts.size());
        for (Artifact artifact : artifacts) {
            if (!isShadowed(artifact, declaredNames)) {
                kept.add(artifact);
            }
        }
        return kept.size() == artifacts.size() ? artifacts : List.copyOf(kept);
    }

    /**
     * Public so a producer can apply the SAME rule twice over: when gating the edges it mints (the
     * coordinator runs link extraction BEFORE this filter, so an extractor is handed placeholders
     * that will be dropped), and when reporting what it minted.
     */
    public static boolean isShadowed(Artifact artifact, Map<String, Set<String>> declaredNames) {
        if (hasSourceLocation(artifact) || artifact.qualifiedName() == null
                || artifact.qualifiedName().isBlank()) {
            return false;
        }
        Set<String> sameProducer = declaredNames.get(artifact.producer());
        if (sameProducer == null || sameProducer.isEmpty()) {
            return false;
        }
        String name = artifact.qualifiedName();
        if (sameProducer.contains(name)) {
            return true;
        }
        for (int dot = name.lastIndexOf('.'); dot > 0; dot = name.lastIndexOf('.', dot - 1)) {
            if (sameProducer.contains(name.substring(0, dot))) {
                return true;
            }
        }
        return false;
    }

    /** The qualified names carried by source-bearing artifacts, keyed by their producer. */
    public static Map<String, Set<String>> declaredNames(List<Artifact> artifacts) {
        Map<String, Set<String>> byProducer = new LinkedHashMap<>();
        for (Artifact artifact : artifacts) {
            if (hasSourceLocation(artifact) && artifact.qualifiedName() != null
                    && !artifact.qualifiedName().isBlank()) {
                byProducer.computeIfAbsent(artifact.producer(), key -> new LinkedHashSet<>())
                        .add(artifact.qualifiedName());
            }
        }
        return byProducer;
    }

    private static boolean hasSourceLocation(Artifact artifact) {
        return artifact.sourceLocation() != null && !artifact.sourceLocation().isBlank();
    }
}
