package io.effective.retrieval.plugin.spring;

import io.effective.retrieval.core.api.model.LinkTypeTier;
import io.effective.retrieval.core.api.plugin.LinkTypeSemanticContribution;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Feature 371 — the semantic tiers for the Spring beans plugin's own link types.
 *
 * <p>{@code injects} is {@link LinkTypeTier#STRUCTURAL_STRONG} and {@code configured_as} is
 * {@link LinkTypeTier#STRUCTURAL_MEDIUM}, both carried over unchanged from the clustering SPI this
 * contribution was promoted from.
 *
 * <p>{@code spring.endpoint.handled_by} is {@link LinkTypeTier#CROSS_STACK}: an HTTP boundary
 * crossing into Java, the same shape as the JAX-RS handler edge.
 */
public class SpringLinkTypeContribution implements LinkTypeSemanticContribution {
    @Override public String pluginId() { return "spring-beans"; }

    @Override public Map<String, LinkTypeTier> linkTypeTiers() {
        return Map.of(
                "injects", LinkTypeTier.STRUCTURAL_STRONG,
                "configured_as", LinkTypeTier.STRUCTURAL_MEDIUM,
                SpringEndpointLinkExtractor.LINK_TYPE, LinkTypeTier.CROSS_STACK
        );
    }

    @Override public Set<String> ownedArtifactKinds() {
        return Set.of("spring.bean");
    }

    /**
     * Feature 529 (FR-003): the HTTP links' attributes graph responses serve as {@code linkFields} — the Feign
     * request line's verb, client path and matched endpoint pattern, and the RestTemplate/WebClient call's recovered
     * client path and matched pattern. Both types are this plugin's ({@code SpringBeansRetrievalPlugin}'s descriptor
     * lists them).
     */
    @Override public Map<String, List<String>> servedLinkFields() {
        return Map.of(
                FeignRequestLineLinkExtractor.LINK_TYPE, List.of(FeignRequestLineLinkExtractor.FIELD_VERB,
                        FeignRequestLineLinkExtractor.FIELD_CLIENT_PATH,
                        FeignRequestLineLinkExtractor.FIELD_MATCHED_PATTERN),
                SpringHttpInvokesLinkExtractor.LINK_TYPE, List.of(SpringHttpInvokesLinkExtractor.FIELD_CLIENT_PATH,
                        SpringHttpInvokesLinkExtractor.FIELD_MATCHED_PATTERN));
    }
}
