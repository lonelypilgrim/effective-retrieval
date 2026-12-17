package io.effective.retrieval.core.runtime.service;

import java.io.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;

/** Private to one project. Only pure text properties survive a successful strict operation. */
final class SourceHistory {
    private record Entry(LinuxSourceGuard.Stamp stamp,StreamedSource.Observation value) {}
    private record State(Map<String,Entry> paths,int dirty,int decodes) {}
    private final AtomicReference<State> state=new AtomicReference<>(new State(Map.of(),-1,0));

    void clear() { state.set(new State(Map.of(),-1,0)); }
    int size() { return state.get().paths.size(); }
    int dirty() { return state.get().dirty; }
    int decodes() { return state.get().decodes; }
    Batch begin() { return new Batch(); }

    final class Batch implements AutoCloseable {
        private final State prior=state.get();
        private final Map<String,Entry> candidate=new HashMap<>();
        private int units,dirty,decodes;
        private boolean bypass,second,completed;

        StreamedSource.Observation read(String path,LinuxSourceGuard.Stamp stamp,InputStream input,
                                        StreamedSource stream) throws IOException {
            if (!second && !bypass && (candidate.size()>=4096 || (units+=path.length())>262144)) {
                bypass=true;
                candidate.clear();
            }
            var old=bypass?null:(second?candidate:prior.paths).get(path);
            boolean match=old!=null && old.stamp.equals(stamp);
            if (!match) decodes++;
            var result=stream.read(input,stamp.size(),match?old.value:null);
            if (!second && !bypass) {
                if (!match) dirty++;
                candidate.put(path,match?old:new Entry(stamp,result));
            }
            return result;
        }

        void nextPass() {
            second=true;
            if (bypass) dirty=-1;
            else for (String key:prior.paths.keySet()) if (!candidate.containsKey(key)) dirty++;
        }

        void commit() {
            state.compareAndSet(prior,new State(Map.copyOf(candidate),dirty,decodes));
            completed=true;
        }

        @Override public void close() {
            if (!completed) clear();
        }
    }
}
