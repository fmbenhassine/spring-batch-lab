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

import javax.sql.DataSource;

import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.core.step.tasklet.Tasklet;
import org.springframework.batch.infrastructure.item.ItemProcessor;
import org.springframework.batch.infrastructure.item.database.JdbcBatchItemWriter;
import org.springframework.batch.infrastructure.item.database.JdbcCursorItemReader;
import org.springframework.batch.infrastructure.item.database.builder.JdbcBatchItemWriterBuilder;
import org.springframework.batch.infrastructure.item.database.builder.JdbcCursorItemReaderBuilder;
import org.springframework.batch.infrastructure.repeat.RepeatStatus;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.support.JdbcTransactionManager;

/**
 * Builds the monthly report of the visits per pet type, in two steps: a chunk-oriented step
 * that aggregates the visits of the last {@code monthsBack} months into a report table, then
 * a tasklet that "publishes" the report. The second step can be made to hang (job parameter
 * {@code hangMillis}) without updating the job repository, which is how a stuck job looks like.
 */
@Configuration
public class VisitsReportJobConfiguration {

	private static final Logger logger = LoggerFactory.getLogger(VisitsReportJobConfiguration.class);

	@Bean
	@StepScope
	public JdbcCursorItemReader<MonthlyVisits> monthlyVisitsReader(DataSource dataSource,
			@Value("#{jobParameters['monthsBack']}") Long monthsBack) {
		return new JdbcCursorItemReaderBuilder<MonthlyVisits>().name("monthlyVisitsReader")
			.dataSource(dataSource)
			.sql("""
					SELECT date_trunc('month', v.visit_date)::date AS month, p.type AS pet_type, count(*) AS visit_count
					FROM visits v JOIN pets p ON p.id = v.pet_id
					WHERE v.visit_date >= date_trunc('month', CURRENT_DATE) - make_interval(months => CAST(? AS integer))
					GROUP BY 1, 2
					ORDER BY 1, 2""")
			.queryArguments(monthsBack.intValue())
			.rowMapper(new DataClassRowMapper<>(MonthlyVisits.class))
			.build();
	}

	@Bean
	public ItemProcessor<MonthlyVisits, MonthlyVisits> monthlyVisitsProcessor(Simulation simulation) {
		return monthlyVisits -> {
			simulation.processItem();
			return monthlyVisits;
		};
	}

	@Bean
	public JdbcBatchItemWriter<MonthlyVisits> monthlyVisitsWriter(DataSource dataSource) {
		return new JdbcBatchItemWriterBuilder<MonthlyVisits>().dataSource(dataSource)
			.sql("""
					INSERT INTO monthly_visit_report (month, pet_type, visit_count)
					VALUES (:month, :petType, :visitCount)
					ON CONFLICT (month, pet_type) DO UPDATE SET visit_count = EXCLUDED.visit_count""")
			.itemSqlParameterSourceProvider(item -> new MapSqlParameterSource().addValue("month", item.month())
				.addValue("petType", item.petType())
				.addValue("visitCount", item.visitCount()))
			.assertUpdates(false)
			.build();
	}

	@Bean
	@StepScope
	public Tasklet publishReportTasklet(JdbcTemplate jdbcTemplate, Simulation simulation,
			@Value("#{jobParameters['hangMillis']}") @Nullable Long hangMillis) {
		return (contribution, chunkContext) -> {
			if (hangMillis != null && hangMillis > 0) {
				logger.warn("Publishing the report is taking forever (hanging for {} ms)...", hangMillis);
				simulation.sleep(hangMillis);
			}
			simulation.failIfUnlucky();
			Integer rows = jdbcTemplate.queryForObject("SELECT count(*) FROM monthly_visit_report", Integer.class);
			logger.info("Visits report published ({} rows)", rows);
			return RepeatStatus.FINISHED;
		};
	}

	@Bean
	public Step aggregateVisitsStep(JobRepository jobRepository, JdbcTransactionManager transactionManager,
			JdbcCursorItemReader<MonthlyVisits> monthlyVisitsReader,
			ItemProcessor<MonthlyVisits, MonthlyVisits> monthlyVisitsProcessor,
			JdbcBatchItemWriter<MonthlyVisits> monthlyVisitsWriter) {
		return new StepBuilder("aggregateVisitsStep", jobRepository).<MonthlyVisits, MonthlyVisits>chunk(10)
			.transactionManager(transactionManager)
			.reader(monthlyVisitsReader)
			.processor(monthlyVisitsProcessor)
			.writer(monthlyVisitsWriter)
			.build();
	}

	@Bean
	public Step publishReportStep(JobRepository jobRepository, JdbcTransactionManager transactionManager,
			Tasklet publishReportTasklet) {
		return new StepBuilder("publishReportStep", jobRepository).tasklet(publishReportTasklet, transactionManager)
			.build();
	}

	@Bean
	public Job visitsReportJob(JobRepository jobRepository, Step aggregateVisitsStep, Step publishReportStep,
			RunningJobsTracker tracker) {
		return new JobBuilder("visitsReportJob", jobRepository).start(aggregateVisitsStep)
			.next(publishReportStep)
			.listener(tracker)
			.build();
	}

}
