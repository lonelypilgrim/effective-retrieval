package io.effective.retrieval.core.runtime.context;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.effective.retrieval.core.runtime.output.ResponseJson;
import java.util.Map;

/** Feature 498 test helper — serialize through the ONE serving path and read the result back as a tree. */
final class PacketWire {

    private static final ObjectMapper READER = new ObjectMapper();

    private PacketWire() {
    }

    static String json(Object record) {
        return ResponseJson.toJson(record);
    }

    static Map<String, Object> tree(Object record) {
        try {
            return READER.readValue(json(record), new TypeReference<Map<String, Object>>() { });
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
