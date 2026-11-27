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

import java.nio.file.Path;

import javax.sql.DataSource;

import org.springframework.batch.core.job.Job;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.Step;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.infrastructure.item.ItemProcessor;
import org.springframework.batch.infrastructure.item.database.JdbcCursorItemReader;
import org.springframework.batch.infrastructure.item.database.builder.JdbcCursorItemReaderBuilder;
import org.springframework.batch.infrastructure.item.file.FlatFileItemWriter;
import org.springframework.batch.infrastructure.item.file.builder.FlatFileItemWriterBuilder;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.FileSystemResource;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.jdbc.support.JdbcTransactionManager;

/**
 * Exports the owners of the clinic to a CSV file, in a single chunk-oriented step.
 * <p>
 * The reader and the writer do not save their state: the file is always written from
 * scratch, so a restarted execution exports everything again. Otherwise, restarting an
 * execution after another one has rewritten the file would fail with "Current file size is
 * smaller than size at last commit".
 */
@Configuration
public class OwnersExportJobConfiguration {

	@Bean
	public JdbcCursorItemReader<Owner> ownersReader(DataSource dataSource) {
		return new JdbcCursorItemReaderBuilder<Owner>().name("ownersReader")
			.saveState(false)
			.dataSource(dataSource)
			.sql("SELECT id, first_name, last_name, address, city, telephone FROM owners ORDER BY id")
			.rowMapper(new DataClassRowMapper<>(Owner.class))
			.build();
	}

	@Bean
	public ItemProcessor<Owner, Owner> ownersProcessor(Simulation simulation) {
		return owner -> {
			simulation.processItem();
			return owner;
		};
	}

	@Bean
	public FlatFileItemWriter<Owner> ownersWriter(@Value("${export.dir}") Path exportDir) {
		return new FlatFileItemWriterBuilder<Owner>().name("ownersWriter")
			.saveState(false)
			.resource(new FileSystemResource(exportDir.resolve("owners.csv")))
			.delimited()
			.names("id", "firstName", "lastName", "address", "city", "telephone")
			.build();
	}

	@Bean
	public Step ownersExportStep(JobRepository jobRepository, JdbcTransactionManager transactionManager,
			JdbcCursorItemReader<Owner> ownersReader, ItemProcessor<Owner, Owner> ownersProcessor,
			FlatFileItemWriter<Owner> ownersWriter) {
		return new StepBuilder("ownersExportStep", jobRepository).<Owner, Owner>chunk(10)
			.transactionManager(transactionManager)
			.reader(ownersReader)
			.processor(ownersProcessor)
			.writer(ownersWriter)
			.build();
	}

	@Bean
	public Job ownersExportJob(JobRepository jobRepository, Step ownersExportStep, RunningJobsTracker tracker) {
		return new JobBuilder("ownersExportJob", jobRepository).start(ownersExportStep).listener(tracker).build();
	}

}
