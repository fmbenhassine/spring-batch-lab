/*
 * Copyright 2026-present the original author or authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      https://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package org.springframework.batch.showcase.petclinic;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.listener.JobExecutionListener;

/**
 * Keeps track, in memory, of the jobs that are running in this JVM, so that the traffic
 * generator runs at most one execution of each job at a time.
 * <p>
 * The job repository cannot be used for that: after a crash, it contains executions that
 * are still {@code STARTED} but will never end, and they would block their job forever.
 */
public class RunningJobsTracker implements JobExecutionListener {

	private final Set<String> reservedJobs = ConcurrentHashMap.newKeySet();

	private final Map<String, JobExecution> runningExecutions = new ConcurrentHashMap<>();

	/**
	 * Reserves a job before launching it.
	 * @return {@code false} if the job is already running (or about to)
	 */
	public boolean tryAcquire(String jobName) {
		return this.reservedJobs.add(jobName);
	}

	public void release(String jobName) {
		this.reservedJobs.remove(jobName);
		this.runningExecutions.remove(jobName);
	}

	public List<JobExecution> getRunningExecutions() {
		return List.copyOf(this.runningExecutions.values());
	}

	@Override
	public void beforeJob(JobExecution jobExecution) {
		this.runningExecutions.put(jobExecution.getJobInstance().getJobName(), jobExecution);
	}

	@Override
	public void afterJob(JobExecution jobExecution) {
		release(jobExecution.getJobInstance().getJobName());
	}

}
