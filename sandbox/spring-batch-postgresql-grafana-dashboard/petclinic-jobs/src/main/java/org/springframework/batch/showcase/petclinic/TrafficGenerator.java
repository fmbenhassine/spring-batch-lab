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
import java.util.Random;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.JobExecution;
import org.springframework.batch.core.job.parameters.JobParameters;
import org.springframework.batch.core.job.parameters.JobParametersBuilder;
import org.springframework.batch.core.launch.JobOperator;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationListener;
import org.springframework.context.event.ContextClosedEvent;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Keeps the job repository busy: at regular intervals, it launches one of the jobs with
 * random parameters, or restarts a failed job instance, or stops a running job. Some runs
 * fail on purpose, some are slow and some hang.
 */
public class TrafficGenerator implements ApplicationListener<ContextClosedEvent> {

	private static final Logger logger = LoggerFactory.getLogger(TrafficGenerator.class);

	/**
	 * Job executions that were the last one of their job instance and did not complete,
	 * so the instance can be restarted.
	 */
	private static final String RESTARTABLE_EXECUTION_QUERY = """
			SELECT e.job_execution_id
			FROM batch_job_execution e
			WHERE e.status IN ('FAILED', 'STOPPED')
			AND e.job_execution_id = (SELECT max(l.job_execution_id) FROM batch_job_execution l
			                          WHERE l.job_instance_id = e.job_instance_id)
			ORDER BY random()
			LIMIT 1""";

	private final Map<String, Job> jobs;

	private final JobOperator jobOperator;

	private final JobRepository jobRepository;

	private final JdbcTemplate jdbcTemplate;

	private final RunningJobsTracker tracker;

	private final boolean enabled;

	private final double failureProbability;

	private final double restartProbability;

	private final double stopProbability;

	private final double hangProbability;

	private final long hangMillis;

	private final Random random = new Random();

	private volatile boolean closing;

	public TrafficGenerator(List<Job> jobs, JobOperator jobOperator, JobRepository jobRepository,
			JdbcTemplate jdbcTemplate, RunningJobsTracker tracker, @Value("${generator.enabled}") boolean enabled,
			@Value("${generator.failure-probability}") double failureProbability,
			@Value("${generator.restart-probability}") double restartProbability,
			@Value("${generator.stop-probability}") double stopProbability,
			@Value("${generator.hang-probability}") double hangProbability,
			@Value("${generator.hang-millis}") long hangMillis) {
		this.jobs = jobs.stream().collect(Collectors.toMap(Job::getName, Function.identity()));
		this.jobOperator = jobOperator;
		this.jobRepository = jobRepository;
		this.jdbcTemplate = jdbcTemplate;
		this.tracker = tracker;
		this.enabled = enabled;
		this.failureProbability = failureProbability;
		this.restartProbability = restartProbability;
		this.stopProbability = stopProbability;
		this.hangProbability = hangProbability;
		this.hangMillis = hangMillis;
	}

	/**
	 * Nothing must be launched while the application is shutting down: the job would be
	 * created in the job repository but never run.
	 */
	@Override
	public void onApplicationEvent(ContextClosedEvent event) {
		this.closing = true;
	}

	@Scheduled(initialDelay = 2000, fixedDelayString = "${generator.interval-ms}")
	public void tick() {
		if (!this.enabled || this.closing) {
			return;
		}
		try {
			if (this.random.nextDouble() < this.stopProbability) {
				stopARunningJob();
			}
			if (this.random.nextDouble() < this.restartProbability && restartAFailedJob()) {
				return;
			}
			launchANewJob();
		}
		catch (Exception ex) {
			logger.warn("The traffic generator could not do its job", ex);
		}
	}

	private void launchANewJob() throws Exception {
		Job job = pickJob();
		if (!this.tracker.tryAcquire(job.getName())) {
			logger.info("{} is still running, nothing to launch this time", job.getName());
			return;
		}
		try {
			this.jobOperator.start(job, parametersFor(job.getName()));
		}
		catch (Exception ex) {
			this.tracker.release(job.getName());
			throw ex;
		}
	}

	private boolean restartAFailedJob() throws Exception {
		List<Long> candidates = this.jdbcTemplate.queryForList(RESTARTABLE_EXECUTION_QUERY, Long.class);
		if (candidates.isEmpty()) {
			return false;
		}
		JobExecution failedExecution = this.jobRepository.getJobExecution(candidates.get(0));
		if (failedExecution == null) {
			return false;
		}
		String jobName = failedExecution.getJobInstance().getJobName();
		if (!this.tracker.tryAcquire(jobName)) {
			return false;
		}
		logger.info("Restarting job execution {} of {} ({})", failedExecution.getId(), jobName,
				failedExecution.getStatus());
		try {
			this.jobOperator.restart(failedExecution);
			return true;
		}
		catch (Exception ex) {
			this.tracker.release(jobName);
			throw ex;
		}
	}

	private void stopARunningJob() throws Exception {
		List<JobExecution> running = this.tracker.getRunningExecutions();
		if (!running.isEmpty()) {
			JobExecution execution = running.get(this.random.nextInt(running.size()));
			logger.info("Stopping job execution {} of {}", execution.getId(),
					execution.getJobInstance().getJobName());
			this.jobOperator.stop(execution);
		}
	}

	private Job pickJob() {
		int dice = this.random.nextInt(100);
		String jobName = dice < 20 ? "ownersExportJob" : (dice < 65 ? "vaccinationRemindersJob" : "visitsReportJob");
		return this.jobs.get(jobName);
	}

	private JobParameters parametersFor(String jobName) {
		// identifying parameters: a new job instance at each run
		JobParametersBuilder builder = new JobParametersBuilder().addLong("run.id", System.currentTimeMillis());
		switch (jobName) {
			case "vaccinationRemindersJob" -> builder.addLong("daysAhead", 7L + this.random.nextInt(44));
			case "visitsReportJob" -> builder.addLong("monthsBack", 3L + this.random.nextInt(22));
			default -> {
			}
		}
		// non identifying parameters: how the run behaves
		builder.addLong("delayMillis", 20L + this.random.nextInt(100), false);
		builder.addDouble("failureRate", this.random.nextDouble() < this.failureProbability ? 0.05 : 0.0, false);
		if (jobName.equals("visitsReportJob") && this.random.nextDouble() < this.hangProbability) {
			builder.addLong("hangMillis", this.hangMillis, false);
		}
		return builder.toJobParameters();
	}

}
