package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import io.effective.retrieval.core.api.model.Artifact;
import io.effective.retrieval.core.api.model.Link;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 490 (T018, data-model §1 "Validation"): the five link invariants over the union of the site-kind,
 * confidence, header-scope, import and static-import fixture graphs, plus one link per (source, target).
 *
 * <p>Feature 492 (data-model §1): the source is a type; {@code members} is sorted and distinct, never holds the
 * source, holds only members the source declares, and is empty on an import-only link; {@code defaultWalk} is
 * {@code exclude} iff import-only, else {@code leaf}.
 */
class ReferencesTypeLinkInvariantTest {

    private static final Set<String> TYPE_KINDS =
            Set.of("java.class", "java.interface", "java.enum", "java.record", "java.annotation");

    @Test
    void everyEmittedLinkSatisfiesTheDataModelInvariants(@TempDir Path root) throws Exception {
        List<ReferencesTypeFixtures.Result> results = List.of(
                ReferencesTypeSiteKindsTest.fixture(root.resolve("sites")),
                ReferencesTypeConfidenceTest.fixture(root.resolve("confidence")),
                ReferencesTypeHeaderScopeTest.fixture(root.resolve("header")),
                ReferencesTypeImportTest.fixture(root.resolve("imports")),
                ReferencesTypeStaticImportTest.fixture(root.resolve("static")));
        int checked = 0;
        int memberCount = 0;
        for (ReferencesTypeFixtures.Result result : results) {
            Map<String, Artifact> artifacts = result.artifacts().stream()
                    .collect(Collectors.toMap(Artifact::id, Function.identity(), (a, b) -> a));
            List<String> pairs = new ArrayList<>();
            for (Link link : result.links()) {
                @SuppressWarnings("unchecked")
                List<String> sites = (List<String>) link.fields().get("sites");
                int count = (Integer) link.fields().get("count");
                boolean importOnly = (Boolean) link.fields().get("importOnly");
                @SuppressWarnings("unchecked")
                List<String> members = (List<String>) link.fields().get("members");

                assertThat(count).as(link.id()).isGreaterThanOrEqualTo(sites.size());
                assertThat(importOnly).as(link.id()).isEqualTo(sites.equals(List.of("import-unused")));
                assertThat(link.fields().get("defaultWalk")).as(link.id()).isEqualTo(importOnly ? "exclude" : "leaf");
                assertThat(artifacts.get(link.sourceId())).as(link.id()).isNotNull()
                        .extracting(Artifact::kind).isIn(TYPE_KINDS);
                assertThat(members).as(link.id()).isNotNull().isSorted().doesNotHaveDuplicates()
                        .doesNotContain(link.sourceId());
                if (importOnly) {
                    assertThat(members).as(link.id()).isEmpty();
                }
                String sourceFqn = artifacts.get(link.sourceId()).qualifiedName();
                for (String member : members) {
                    Artifact declared = artifacts.get(member);
                    assertThat(declared).as(link.id() + " " + member).isNotNull();
                    assertThat(JavaCallProjectIndex.containingTypeOf(declared)
                            .orElseGet(() -> JavaCallProjectIndex.typeOfMember(declared)))
                            .as(link.id() + " " + member).isEqualTo(sourceFqn);
                    memberCount++;
                }
                assertThat(artifacts.get(link.targetId())).as(link.id()).isNotNull()
                        .extracting(Artifact::kind).isIn(TYPE_KINDS);
                assertThat(link.sourceId()).as(link.id()).isNotEqualTo(link.targetId());
                // Beyond the five: the source is an artifact, sites are sorted and distinct, ids are unique.
                assertThat(artifacts).as(link.id()).containsKey(link.sourceId());
                assertThat(sites).as(link.id()).isSorted().doesNotHaveDuplicates();
                pairs.add(link.sourceId() + " " + link.targetId());
                checked++;
            }
            assertThat(pairs).doesNotHaveDuplicates();
            assertThat(result.links()).extracting(Link::id).isSorted();
        }
        assertThat(checked).isGreaterThan(40);
        assertThat(memberCount).isGreaterThan(30);
    }
}
