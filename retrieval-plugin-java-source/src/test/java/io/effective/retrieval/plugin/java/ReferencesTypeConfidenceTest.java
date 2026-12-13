package io.effective.retrieval.plugin.java;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/**
 * Feature 490 (T016, FR-007): every accepted tier is {@code EXACT} except a unique on-demand import, which is
 * {@code INFERRED}; a link takes the best confidence of its sites.
 *
 * <p>Feature 492: links are per type, so each case whose confidence is probed sits in its own type ({@code OnDemand}
 * holds only the on-demand site, {@code Mixed} the mixed member); every row also names its members and walk.
 */
class ReferencesTypeConfidenceTest {

    private static final String THING = "package p;\n\npublic class Thing {\n}\n";
    private static final String OTHER = "package p;\n\npublic class Other {\n}\n";
    private static final String BASE = """
            package t;

            public class Base {
                public static class Inner {
                }
            }
            """;
    private static final String OUTER = """
            package p;

            public class Outer {
                public static class Nested {
                }
            }
            """;

    private static final String TIERS = """
            package t;

            import p.Outer;
            import p.Thing;
            import p.*;

            public class Tiers extends Base {
                p.Other qualified;
                Outer.Nested partial;
                Inner enclosing;
                Thing imported;
                Target samePackage;
            }
            """;

    private static final String ON_DEMAND = """
            package u;

            import p.*;

            public class OnDemand {
                Other inferred;
            }
            """;

    private static final String MIXED = """
            package u;

            import p.*;

            public class Mixed {
                Other mixed(p.Other exact) {
                    return exact;
                }
            }
            """;

    static ReferencesTypeFixtures.Result fixture(Path project) throws Exception {
        return ReferencesTypeFixtures.on(project,
                "p/Thing.java", THING,
                "p/Other.java", OTHER,
                "p/Outer.java", OUTER,
                "t/Base.java", BASE,
                "t/Tiers.java", TIERS,
                "u/OnDemand.java", ON_DEMAND,
                "u/Mixed.java", MIXED);
    }

    @Test
    void everyAcceptedTierIsExactAndAUniqueOnDemandNameIsInferred(@TempDir Path project) throws Exception {
        ReferencesTypeFixtures.Result result = fixture(project);
        String tiers = "java.class:t.Tiers -> ";
        String field = " m=[java.field:t.Tiers#";

        assertThat(result.lines()).containsExactlyInAnyOrder(
                tiers + "java.class:p.Other [field] n=1 EXACT @8" + field + "qualified] leaf",
                // Outer.Nested resolved its head through `import p.Outer;`, so that import folds in (FR-002).
                tiers + "java.class:p.Outer.Nested [field, import-used] n=2 EXACT @9" + field + "partial] leaf",
                tiers + "java.class:t.Base.Inner [field] n=1 EXACT @10" + field + "enclosing] leaf",
                // A single import folds into the link that used it: the member line stays the evidence.
                tiers + "java.class:p.Thing [field, import-used] n=2 EXACT @11" + field + "imported] leaf",
                tiers + "java.class:t.Target [field] n=1 EXACT @12" + field + "samePackage] leaf",
                "java.class:u.OnDemand -> java.class:p.Other [field] n=1 INFERRED @6"
                        + " m=[java.field:u.OnDemand#inferred] leaf",
                // An on-demand return type and a qualified parameter: the best site decides; the return type is
                // the first site, so it is the evidence line.
                "java.class:u.Mixed -> java.class:p.Other [parameter, return] n=2 EXACT @6"
                        + " m=[java.method:u.Mixed#mixed(p.Other)] leaf");
        assertThat(result.refused()).containsEntry("ambiguous", 0).containsEntry("unresolved", 0);
    }

    @Test
    void theEvidenceCarriesTheLinksConfidence(@TempDir Path project) throws Exception {
        ReferencesTypeFixtures.Result result = fixture(project);

        assertThat(result.link("java.class:u.OnDemand", "java.class:p.Other").evidence().getFirst()
                .confidence()).isEqualTo(io.effective.retrieval.core.api.model.Confidence.INFERRED);
        assertThat(result.link("java.class:u.Mixed", "java.class:p.Other").evidence().getFirst()
                .confidence()).isEqualTo(io.effective.retrieval.core.api.model.Confidence.EXACT);
    }
}
