package io.effective.retrieval.core.runtime.fixcontext.packing;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** One lossless map projection for standalone and embedded packing evidence. */
public final class PackingEvidencePayload {
    private PackingEvidencePayload() { }
    public static Map<String, Object> toPayload(PackingEvidence ev) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("scoreBasis", ev.scoreBasis());
        out.put("kept", ev.kept());
        out.put("dropped", ev.dropped());
        if (ev.minKeptScore() != null) {
            out.put("minKeptScore", ev.minKeptScore());
        }
        if (ev.maxDroppedScore() != null) {
            out.put("maxDroppedScore", ev.maxDroppedScore());
        }
        out.put("byteTrimmed", ev.byteTrimmed());
        List<Map<String, Object>> top = new java.util.ArrayList<>();
        for (PackingEvidence.Dropped d : ev.topDropped()) {
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("id", d.id());
            e.put("score", d.score());
            top.add(e);
        }
        out.put("topDropped", top);
        out.put("weights", ev.weights());
        out.put("configWarnings", ev.configWarnings());
        return out;
    }
}
