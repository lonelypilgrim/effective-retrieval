package com.acme;

import org.springframework.scheduling.annotation.Scheduled;

/**
 * One {@code @Scheduled run()} entrypoint whose {@code (FQCN, "run")} name lookup matches BOTH overloads
 * ({@code run()} and the un-annotated {@code run(String)}) — the name-keyed index returns ≥2 candidate
 * {@code java.method} artifacts, driving the deterministic lexicographically-smallest pick + a
 * {@code scheduling.target_ambiguous} (WARN).
 */
public class Ambiguous {

    @Scheduled(cron = "0 0 5 * * *")
    public void run() {
    }

    public void run(String arg) {
    }
}
