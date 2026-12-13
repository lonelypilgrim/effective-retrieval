package io.effective.retrieval.core.runtime.review;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.GraphSnapshot;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Feature 227 (F5-lite): a PURE, deterministic, total citation-FORM normalizer for advisory grounding. Built
 * ONCE per {@link CitedIdVerifier#verify} call and consulted ONLY on the would-be-UNRESOLVED branch (after
 * {@code snapshot.exists(id)} AND the Feature 223 {@link PacketFactIndex} check have both failed). It tolerates
 * non-canonical citation FORM without ever grounding a fabrication: a citation resolves IFF it canonicalizes to
 * EXACTLY ONE real entity.
 *
 * <p>Construction performs a single O(N) pass over {@code snapshot.artifacts()} (invoked exactly once, D8),
 * indexing {@code java.method:} ids ONLY (fields/constructors excluded, D7) by {@code (ownerFQCN, methodName)}
 * and by {@code (ownerSimpleName, methodName)} (D2); each entry carries only the canonical id. There is NO
 * simple-method-name-only index — an owner segment is REQUIRED (D1). Resolution reads only candidate-set SIZE
 * plus the single element, so it is independent of {@code artifacts()} insertion order (D9).
 *
 * <p>Forms (fixed, documented order — FR-015):
 * <ol>
 *   <li>token containing {@code #} → method reference {@code Owner#method[(params)]} (owner REQUIRED). Any
 *       cited params are STRIPPED (everything from the first {@code (} onward is ignored — see D3) and the token
 *       is resolved through the param-less {@code (owner, name)} uniqueness gate: it grounds IFF EXACTLY ONE
 *       {@code java.method:} artifact matches {@code (owner, name)} (≥ 2 overloads → UNRESOLVED, safe);</li>
 *   <li>token with no {@code #} and no {@code :} kind prefix → candidate bare-module token (checks
 *       {@code factIndex.contains("module:"+token)});</li>
 *   <li>anything else → empty.</li>
 * </ol>
 */
final class ArtifactCitationNormalizer {

    private static final String METHOD_PREFIX = "java.method:";

    private final Map<OwnerName, Set<MethodEntry>> byFqcnAndName;
    private final Map<OwnerName, Set<MethodEntry>> bySimpleOwnerAndName;
    private final PacketFactIndex factIndex;

    private ArtifactCitationNormalizer(Map<OwnerName, Set<MethodEntry>> byFqcnAndName,
            Map<OwnerName, Set<MethodEntry>> bySimpleOwnerAndName, PacketFactIndex factIndex) {
        this.byFqcnAndName = byFqcnAndName;
        this.bySimpleOwnerAndName = bySimpleOwnerAndName;
        this.factIndex = factIndex;
    }

    /**
     * Build the normalizer in ONE pass over {@code snapshot.artifacts()} ({@code java.method:} ids only).
     * Null-safe: a {@code null} snapshot yields empty indices. {@code artifacts()} is consumed exactly once.
     */
    static ArtifactCitationNormalizer of(GraphSnapshot snapshot, PacketFactIndex factIndex) {
        Map<OwnerName, Set<MethodEntry>> byFqcn = new HashMap<>();
        Map<OwnerName, Set<MethodEntry>> bySimple = new HashMap<>();
        if (snapshot != null) {
            for (Artifact artifact : snapshot.artifacts()) {
                if (artifact == null) {
                    continue;
                }
                String id = artifact.id();
                if (id == null || !id.startsWith(METHOD_PREFIX)) {
                    continue; // D7: java.method: only — fields/constructors/other kinds excluded.
                }
                MethodEntry entry = parse(id);
                if (entry == null) {
                    continue;
                }
                byFqcn.computeIfAbsent(new OwnerName(entry.ownerFqcn, entry.methodName), k -> new HashSet<>())
                        .add(entry);
                bySimple.computeIfAbsent(new OwnerName(entry.ownerSimpleName, entry.methodName),
                        k -> new HashSet<>()).add(entry);
            }
        }
        return new ArtifactCitationNormalizer(byFqcn, bySimple, factIndex);
    }

    /**
     * Canonicalize {@code rawCitedId} to the unique real entity it names, or {@link Optional#empty()} when it
     * is null/blank/unrecognized, owner-less, fabricated, or ambiguous (≥ 2 candidates). Never throws; never
     * picks a winner among multiple candidates.
     */
    Optional<String> normalize(String rawCitedId) {
        if (rawCitedId == null) {
            return Optional.empty();
        }
        String raw = rawCitedId.strip();
        if (raw.isEmpty()) {
            return Optional.empty();
        }
        int hash = raw.indexOf('#');
        if (hash >= 0) {
            return normalizeMethod(raw, hash);
        }
        // No '#': a bare-module candidate only when it carries no kind prefix (':' absent).
        if (raw.indexOf(':') < 0) {
            return factIndex != null && factIndex.contains("module:" + raw)
                    ? Optional.of("module:" + raw)
                    : Optional.empty();
        }
        return Optional.empty();
    }

    private Optional<String> normalizeMethod(String raw, int hash) {
        String owner = raw.substring(0, hash);
        if (owner.isEmpty()) {
            return Optional.empty(); // D1: owner segment is REQUIRED.
        }
        String rest = raw.substring(hash + 1);
        // D3: any cited params are IGNORED — strip everything from the first '(' onward and resolve through the
        // param-less (owner, name) uniqueness gate. The real indexer renders params as FQCN-qualified, generics-
        // retained, varargs-as-'...' strings that realistic LLM citations never reproduce, so overload matching by
        // params is unachievable; we prefer false-UNRESOLVED over a broken/false match.
        int open = rest.indexOf('(');
        String methodName = open >= 0 ? rest.substring(0, open) : rest;
        if (methodName.isEmpty()) {
            return Optional.empty();
        }
        // D2: FQCN match if the cited owner contains '.', else simple-owner match.
        Map<OwnerName, Set<MethodEntry>> index = owner.indexOf('.') >= 0 ? byFqcnAndName : bySimpleOwnerAndName;
        Set<MethodEntry> candidates = index.get(new OwnerName(owner, methodName));
        if (candidates == null || candidates.isEmpty()) {
            return Optional.empty(); // fabrication / owner mismatch / field-constructor collision (D7).
        }
        // Resolve IFF exactly one candidate matches (owner, name); ≥ 2 overloads → empty (D2 uniqueness gate).
        return uniqueId(candidates);
    }

    private static Optional<String> uniqueId(Set<MethodEntry> candidates) {
        return candidates.size() == 1 ? Optional.of(candidates.iterator().next().canonicalId) : Optional.empty();
    }

    /** Parse a canonical {@code java.method:<FQCN>#<name>(<params>)} id into its components. */
    private static MethodEntry parse(String id) {
        String body = id.substring(METHOD_PREFIX.length()); // <FQCN>#<name>(<params>)
        int hash = body.indexOf('#');
        if (hash <= 0) {
            return null;
        }
        String fqcn = body.substring(0, hash);
        String rest = body.substring(hash + 1);
        int open = rest.indexOf('(');
        if (open < 0) {
            return null;
        }
        String name = rest.substring(0, open);
        if (name.isEmpty()) {
            return null;
        }
        int lastDot = fqcn.lastIndexOf('.');
        String simple = lastDot >= 0 ? fqcn.substring(lastDot + 1) : fqcn;
        return new MethodEntry(id, fqcn, simple, name);
    }

    /** A composite (owner, methodName) map key. */
    private record OwnerName(String owner, String methodName) {
    }

    /** A parsed method-artifact entry. */
    private record MethodEntry(String canonicalId, String ownerFqcn, String ownerSimpleName, String methodName) {
    }
}
