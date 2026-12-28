package io.effective.retrieval.core.runtime.service;

import java.util.*;
import static io.effective.retrieval.core.runtime.service.AgentCallers.Site;

/** Order only verified sites. Path rounds restart at each evidence grade. */
final class RankedEvidence {
    static final Comparator<Site> WITHIN_PATH=Comparator.comparing((Site s)->s.edge().targetId())
            .thenComparing(s->s.caller().id()).thenComparingInt(s->s.token().line())
            .thenComparingInt(s->s.token().column()).thenComparing(s->s.edge().id())
            .thenComparingInt(s->s.token().evidenceIndex());

    private static void rank(Deque<Site> sites,Map<String,Map<String,Object>> roles) {
        var strong=new TreeMap<String,Deque<Site>>();
        var other=new TreeMap<String,Deque<Site>>();
        for(var site:sites) {
            var role=roles.get(site.caller().id());
            boolean preferred=site.test()?"junit".equals(role.get("kind")):role.containsKey("mapping");
            (preferred?strong:other).computeIfAbsent(site.caller().sourceLocation(),k->new ArrayDeque<>()).add(site);
        }
        sites.clear();
        for(var grade:List.of(strong,other)) {
            var paths=new ArrayDeque<Deque<Site>>();
            for(var path:grade.values()) paths.add(new ArrayDeque<>(path.stream().sorted(WITHIN_PATH).toList()));
            while(!paths.isEmpty()) {
                var path=paths.remove();
                sites.add(path.remove());
                if (!path.isEmpty()) paths.add(path);
            }
        }
    }

    static Site take(Deque<Site> controllers,Deque<Site> tests,int index) {
        return (controllers.isEmpty() || index%2==1 && !tests.isEmpty()?tests:controllers).remove();
    }

    static void seek(Deque<Site> controllers,Deque<Site> tests,Map<String,Map<String,Object>> roles,int offset) {
        rank(controllers,roles);
        rank(tests,roles);
        for(int i=0;i<offset;i++) take(controllers,tests,i);
    }
}
