package io.effective.retrieval.plugin.java;

import io.effective.retrieval.core.api.model.Confidence;
import io.effective.retrieval.core.api.model.Evidence;
import io.effective.retrieval.core.api.model.Link;
import io.effective.retrieval.core.api.model.EvidencePrecision;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class VerifiedTypeUseTest {
    private final JavaLinkTypeContribution plugin = new JavaLinkTypeContribution();

    private boolean verified(String type, Map<String,Object> fields, String site) {
        var e = new Evidence("java-source","X.java",4,4,"ignored","java-source:references_type:"+site,
                Confidence.EXACT,EvidencePrecision.EXACT_RANGE);
        var link = new Link("id","java.class:X","java.class:Y",type,Confidence.EXACT,
                "java-source:references_type",fields,"java-source","gen",List.of(e));
        return plugin.confirmsTypeUse(link);
    }

    @Test
    void importsAndUnknownOrContradictorySitesCannotQualify() {
        String type = "references_type";
        for (String site : JavaTypeReferenceSites.KINDS) {
            if (site.startsWith("import-")) continue;
            assertTrue(verified(type,Map.of("sites",List.of("import-used",site),"importOnly",false),site),site);
        }
        Map<String,Object> valid = Map.of("importOnly",false,"sites",List.of("field"));
        assertFalse(verified("calls",valid,"field"));
        assertFalse(verified(type,valid,"cast"));
        assertFalse(verified(type,Map.of("sites",List.of("field")),"field"));
        for (Object value : List.of(true,"false",0)) {
            assertFalse(verified(type,Map.of("sites",List.of("field"),"importOnly",value),"field"));
        }
        for (Object sites : List.of("field",List.of(),List.of("unknown"),List.of(42),
                List.of("import-unused"),List.of("import-used"),List.of("import-unused","field"))) {
            assertFalse(verified(type,Map.of("sites",sites,"importOnly",false),"field"),sites.toString());
        }
    }
}
