package io.effective.retrieval.plugin.jaxrs;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import io.effective.retrieval.core.api.model.Link;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * Feature 350 (FR-011b, FR-011a) — links {@code jaxrs.endpoint} to the {@code jaxrs.application} it
 * mounts under, by longest-matching package prefix (Noir's association algorithm; ported, not copied).
 *
 * <p><b>This being a LINK rather than an endpoint field is what keeps the plugin
 * {@code PER_FILE_SAFE}.</b> Link extraction is recomputed project-wide from the artifact set on
 * every run, so adding or removing an {@code @ApplicationPath} type re-associates every unchanged
 * resource without re-extracting a single file. As a field it would have been stale the moment the
 * application type changed.
 *
 * <p>All three degenerate cases are closed, and two of them refuse:
 * <ul>
 *   <li><b>No match</b> — no application shares any package prefix with the resource. This is the
 *       Killbill and Syncope case, both at zero declarations. No link, and <b>no diagnostic</b>:
 *       absence is the normal state, not an anomaly, and a diagnostic per endpoint would bury the
 *       channel on every corpus that simply does not use the annotation.</li>
 *   <li><b>Tie</b> — two or more applications match at the same longest prefix. No link, and one
 *       {@code jaxrs.application_path.ambiguous} naming every tied declaration. A wrong deployment
 *       prefix is a published false fact, so a tie is refused exactly as an underivable template is.</li>
 *   <li><b>Non-derivable value</b> — handled upstream in the artifact extractor, which mints no
 *       application at all, so it never reaches this class.</li>
 * </ul>
 */
public class JaxrsMountedUnderLinkExtractor {

    static final String LINK_TYPE = "jaxrs.endpoint.mounted_under";
    static final String PRODUCER = "jaxrs";

    /** One tie, for the caller to diagnose — with enough context to locate and filter it. */
    public record AmbiguousMount(String endpointId, List<String> applicationTypes,
            String endpointSourceLocation, String generationId) {
    }

    public List<Link> extract(List<Artifact> artifacts) {
        return extract(artifacts, new ArrayList<>());
    }

    public List<Link> extract(List<Artifact> artifacts, List<AmbiguousMount> ambiguousSink) {
        List<Artifact> applications = artifacts.stream()
                .filter(a -> JaxrsApplicationArtifactExtractor.KIND.equals(a.kind())).toList();
        if (applications.isEmpty()) {
            return List.of();
        }
        List<Link> links = new ArrayList<>();
        for (Artifact endpoint : artifacts) {
            if (!JaxrsEndpointArtifactExtractor.KIND.equals(endpoint.kind())) {
                continue;
            }
            String handlerPackage = packageOf(String.valueOf(endpoint.fields().get("handlerType")));
            int longest = -1;
            List<Artifact> best = new ArrayList<>();
            for (Artifact application : applications) {
                String applicationPackage = String.valueOf(application.fields().get("applicationPackage"));
                if (!sharesPrefix(handlerPackage, applicationPackage)) {
                    continue;
                }
                int length = applicationPackage.length();
                if (length > longest) {
                    longest = length;
                    best = new ArrayList<>(List.of(application));
                } else if (length == longest) {
                    best.add(application);
                }
            }
            if (best.isEmpty()) {
                continue; // no match — normal, and deliberately silent.
            }
            if (best.size() > 1) {
                ambiguousSink.add(new AmbiguousMount(endpoint.id(), best.stream()
                        .map(a -> String.valueOf(a.fields().get("applicationType"))).sorted().toList(),
                        endpoint.sourceLocation(), endpoint.generationId()));
                continue; // tie — refuse rather than publish a wrong prefix.
            }
            links.add(link(endpoint, best.getFirst()));
        }
        return links.stream().sorted(Comparator.comparing(Link::id)).toList();
    }

    /** The application's package must be a package-boundary-aligned prefix of the handler's. */
    private static boolean sharesPrefix(String handlerPackage, String applicationPackage) {
        if (applicationPackage.isEmpty()) {
            return true;
        }
        return handlerPackage.equals(applicationPackage)
                || handlerPackage.startsWith(applicationPackage + ".");
    }

    private static String packageOf(String typeFqn) {
        int lastDot = typeFqn.lastIndexOf('.');
        return lastDot < 0 ? "" : typeFqn.substring(0, lastDot);
    }

    private static Link link(Artifact endpoint, Artifact application) {
        Evidence evidence = new Evidence(PRODUCER, application.sourceLocation(),
                application.evidence().isEmpty() ? null : application.evidence().getFirst().lineStart(),
                application.evidence().isEmpty() ? null : application.evidence().getFirst().lineEnd(),
                "", "JAX-RS application mount, by longest package prefix",
                // INFERRED, always: package-prefix association is a convention the JAX-RS
                // specification does not define. Publishing it EXACT would overstate a heuristic.
                Confidence.INFERRED, EvidencePrecision.EXACT_RANGE);
        return new Link(LINK_TYPE + ":" + endpoint.id() + "->" + application.id(),
                endpoint.id(), application.id(), LINK_TYPE, Confidence.INFERRED,
                "Endpoint mounts under this JAX-RS application (longest package prefix)",
                Map.of(), PRODUCER, endpoint.generationId(), List.of(evidence));
    }
}
