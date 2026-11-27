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

import com.zaxxer.hikari.HikariDataSource;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration
public class InfrastructureConfiguration {

	@Bean(destroyMethod = "close")
	public HikariDataSource dataSource(@Value("${db.url}") String url, @Value("${db.username}") String username,
			@Value("${db.password}") String password) {
		HikariDataSource dataSource = new HikariDataSource();
		dataSource.setJdbcUrl(url);
		dataSource.setUsername(username);
		dataSource.setPassword(password);
		dataSource.setMaximumPoolSize(10);
		return dataSource;
	}

	@Bean
	public JdbcTemplate jdbcTemplate(DataSource dataSource) {
		return new JdbcTemplate(dataSource);
	}

	@Bean
	public JdbcTransactionManager transactionManager(DataSource dataSource) {
		return new JdbcTransactionManager(dataSource);
	}

	/**
	 * Runs the jobs in the background, so that several of them can be running at the same
	 * time. This is the task executor used by the job operator ({@code taskExecutorRef} of
	 * {@code @EnableBatchProcessing} defaults to a bean named {@code taskExecutor}).
	 */
	@Bean
	public ThreadPoolTaskExecutor taskExecutor(@Value("${batch.threads}") int threads) {
		ThreadPoolTaskExecutor taskExecutor = new ThreadPoolTaskExecutor();
		taskExecutor.setThreadNamePrefix("batch-");
		taskExecutor.setCorePoolSize(threads);
		taskExecutor.setMaxPoolSize(threads);
		// On shutdown, the running jobs are interrupted: give them time to record that they failed in the job
		// repository before the connection pool is closed. Otherwise they stay STARTED forever.
		taskExecutor.setAwaitTerminationSeconds(15);
		return taskExecutor;
	}

	@Bean(destroyMethod = "shutdown")
	public ThreadPoolTaskScheduler taskScheduler() {
		ThreadPoolTaskScheduler taskScheduler = new ThreadPoolTaskScheduler();
		taskScheduler.setThreadNamePrefix("generator-");
		taskScheduler.setPoolSize(1);
		return taskScheduler;
	}

}
