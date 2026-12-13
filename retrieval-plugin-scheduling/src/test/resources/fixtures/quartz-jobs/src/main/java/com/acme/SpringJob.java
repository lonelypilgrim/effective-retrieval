package com.acme;

import org.quartz.JobExecutionContext;
import org.springframework.scheduling.quartz.QuartzJobBean;

public class SpringJob extends QuartzJobBean {

    @Override
    protected void execute(JobExecutionContext ctx) {
    }
}
