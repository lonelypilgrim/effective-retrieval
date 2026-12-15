package io.effective.retrieval.core.runtime.coverage;

import io.effective.retrieval.core.api.model.TestReferences;
import io.effective.retrieval.core.runtime.output.CompactJsonSizer;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/** Common projection. Test whole prefixes because removing a row can change compacted defaults. */
public final class TestReferencePayload {
    private TestReferencePayload() {}

    public static TestReferences fit(TestReferences refs, Map<String,Object> original, int limit) {
        var copy = new LinkedHashMap<>(original);
        for (int count = refs.items().size(); count >= 0; count--) {
            var prefix = refs.prefix(count);
            copy.put("testReferences", of(prefix));
            try {
                if (!CompactJsonSizer.measure(copy,limit).exceededLimit()) return prefix;
            } catch (IOException | RuntimeException failure) {
                return null;
            }
        }
        return null;
    }

    public static Map<String,Object> of(TestReferences refs) {
        var section = new LinkedHashMap<String,Object>();
        var rows = new ArrayList<Map<String,Object>>();
        for (var item : refs.items()) {
            var row = new LinkedHashMap<String,Object>();
            row.put("subjectId",item.subjectId());
            row.put("testClassId",item.testClassId());
            row.put("testClass",item.testClass());
            row.put("sourceId",item.sourceId());
            row.put("linkId",item.linkId());
            row.put("ownerId",item.ownerId());
            row.put("sourcePath",item.sourcePath());
            row.put("lineStart",item.lineStart());
            row.put("lineEnd",item.lineEnd());
            row.put("precision",item.precision().name());
            row.put("producer",item.producer());
            row.put("reason",item.reason());
            row.put("confidence",item.confidence().name());
            rows.add(row);
        }
        section.put("items",rows);
        section.put("partial",refs.partial());
        section.put("caveat",refs.caveat());
        return section;
    }
}
