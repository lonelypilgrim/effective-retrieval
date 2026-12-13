package com.acme;

/** Interface — matches the literal {@code extends org.quartz.Job} but is NOT a concrete runnable job. */
public interface MarkerJob extends org.quartz.Job {
}
