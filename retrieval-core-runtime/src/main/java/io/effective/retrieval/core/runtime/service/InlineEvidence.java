package io.effective.retrieval.core.runtime.service;

import java.util.*;

/** Project a checked anchor in the same observation. Never creates or redeems a grant. */
record InlineEvidence(AgentReferences refs,ReferenceTree tree,boolean sites) {
    static boolean flags(Map<String,Object> args) {
        return Boolean.TRUE.equals(args.getOrDefault("inline",true))
                && Boolean.TRUE.equals(args.getOrDefault("references",true));
    }

    boolean add(Map<String,Object> row,AgentReferences.Anchor anchor) {
        var source=part(anchor,false);
        if (source==null) return false;
        if (!anchor.preview()) {
            var citation=part(anchor,true);
            if (citation==null) return false;
            row.put("citation",citation);
        }
        row.put("source",source);
        return true;
    }

    private Map<String,Object> part(AgentReferences.Anchor anchor,boolean cite) {
        var result=refs.renderDefault(tree,anchor,cite);
        if (result.containsKey("error")) return null;
        if (sites) {
            result.put("verification","sites");
            result.put("resolution","indexed");
            result.put("currentComplete","unknown");
        }
        return AgentLookup.size(result)<=4096 ? result : null;
    }
}
