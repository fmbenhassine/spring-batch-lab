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

import java.util.regex.Pattern;

import javax.sql.DataSource;

import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.infrastructure.item.ItemProcessor;
import org.springframework.batch.infrastructure.item.database.JdbcBatchItemWriter;
import org.springframework.batch.infrastructure.item.database.JdbcCursorItemReader;
import org.springframework.batch.infrastructure.item.database.builder.JdbcBatchItemWriterBuilder;
import org.springframework.batch.infrastructure.item.database.builder.JdbcCursorItemReaderBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.support.JdbcTransactionManager;

/**
 * Creates a reminder for each pet whose vaccination is due in the next {@code daysAhead}
 * days. Owners without an email address are filtered, and owners with a malformed one are
 * skipped, so the step execution has non-zero filter and skip counts.
 */
@Configuration
public class VaccinationRemindersJobConfiguration {

	private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

	@Bean
	@StepScope
	public JdbcCursorItemReader<PetReminder> remindersReader(DataSource dataSource,
			@Value("#{jobParameters['daysAhead']}") Long daysAhead) {
		return new JdbcCursorItemReaderBuilder<PetReminder>().name("remindersReader")
			.dataSource(dataSource)
			.sql("""
					SELECT p.id AS pet_id, p.name AS pet_name, p.next_vaccination_due AS due_date, o.email AS owner_email
					FROM pets p JOIN owners o ON o.id = p.owner_id
					WHERE p.next_vaccination_due BETWEEN CURRENT_DATE AND CURRENT_DATE + CAST(? AS integer)
					ORDER BY p.id""")
			.queryArguments(daysAhead.intValue())
			.rowMapper(new DataClassRowMapper<>(PetReminder.class))
			.build();
	}

	@Bean
	public ItemProcessor<PetReminder, PetReminder> remindersProcessor(Simulation simulation) {
		return reminder -> {
			simulation.processItem();
			String email = reminder.ownerEmail();
			if (email == null || email.isBlank()) {
				return null; // filtered: nobody to remind
			}
			if (!EMAIL.matcher(email).matches()) {
				throw new InvalidContactException(
						"Malformed email '" + email + "' for the owner of pet " + reminder.petId());
			}
			return reminder;
		};
	}

	@Bean
	public JdbcBatchItemWriter<PetReminder> remindersWriter(DataSource dataSource) {
		return new JdbcBatchItemWriterBuilder<PetReminder>().dataSource(dataSource)
			.sql("""
					INSERT INTO vaccination_reminders (pet_id, due_date, owner_email)
					VALUES (:petId, :dueDate, :ownerEmail)
					ON CONFLICT (pet_id, due_date) DO NOTHING""")
			.itemSqlParameterSourceProvider(reminder -> new MapSqlParameterSource().addValue("petId", reminder.petId())
				.addValue("dueDate", reminder.dueDate())
				.addValue("ownerEmail", reminder.ownerEmail()))
			.assertUpdates(false)
			.build();
	}

	@Bean
	public Step sendRemindersStep(JobRepository jobRepository, JdbcTransactionManager transactionManager,
			JdbcCursorItemReader<PetReminder> remindersReader,
			ItemProcessor<PetReminder, PetReminder> remindersProcessor, JdbcBatchItemWriter<PetReminder> remindersWriter) {
		return new StepBuilder("sendRemindersStep", jobRepository).<PetReminder, PetReminder>chunk(10)
			.transactionManager(transactionManager)
			.reader(remindersReader)
			.processor(remindersProcessor)
			.writer(remindersWriter)
			.faultTolerant()
			.skip(InvalidContactException.class)
			.skipLimit(100)
			.build();
	}

	@Bean
	public Job vaccinationRemindersJob(JobRepository jobRepository, Step sendRemindersStep,
			RunningJobsTracker tracker) {
		return new JobBuilder("vaccinationRemindersJob", jobRepository).start(sendRemindersStep)
			.listener(tracker)
			.build();
	}

}
