package com.acme;

import org.quartz.Job;
import org.quartz.JobExecutionContext;

/** Concrete positive control — directly {@code implements org.quartz.Job}, so it IS a runnable job. */
public class ConcreteJob implements Job {

    @Override
    public void execute(JobExecutionContext ctx) {
    }
}
