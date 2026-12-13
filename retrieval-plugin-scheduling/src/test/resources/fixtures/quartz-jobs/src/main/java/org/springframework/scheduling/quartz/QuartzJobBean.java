package org.springframework.scheduling.quartz;

import org.quartz.JobExecutionContext;

public abstract class QuartzJobBean {

    protected abstract void execute(JobExecutionContext context);
}
