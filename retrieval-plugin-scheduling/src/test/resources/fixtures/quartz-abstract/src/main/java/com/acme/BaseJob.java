package com.acme;

import org.quartz.JobExecutionContext;
import org.springframework.scheduling.quartz.QuartzJobBean;

/** Abstract base — matches the literal {@code extends QuartzJobBean} but is NOT a concrete runnable job. */
public abstract class BaseJob extends QuartzJobBean {

    @Override
    protected void execute(JobExecutionContext ctx) {
    }
}
