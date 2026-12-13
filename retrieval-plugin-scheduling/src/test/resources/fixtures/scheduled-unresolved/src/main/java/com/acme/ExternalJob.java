package com.acme;

import org.quartz.Job;
import org.quartz.JobExecutionContext;

/**
 * A Quartz job whose {@code execute}/class is NOT indexed (the org.quartz stubs are intentionally
 * absent from this fixture) — the {@code scheduling.runs} resolution must fall back honestly
 * (INFERRED java.class when the class is indexed, else NO link + scheduling.target_unresolved).
 */
public class ExternalJob implements Job {

    @Override
    public void execute(JobExecutionContext ctx) {
    }
}
