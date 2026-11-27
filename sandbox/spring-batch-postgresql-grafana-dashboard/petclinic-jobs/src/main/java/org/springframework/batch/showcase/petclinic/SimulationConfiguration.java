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

import org.jspecify.annotations.Nullable;

import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class SimulationConfiguration {

	@Bean
	public FailureInjector failureInjector() {
		return new FailureInjector();
	}

	@Bean
	public RunningJobsTracker runningJobsTracker() {
		return new RunningJobsTracker();
	}

	/**
	 * Per step execution, configured with the {@code delayMillis} and {@code failureRate}
	 * job parameters (both optional).
	 */
	@Bean
	@StepScope
	public Simulation simulation(FailureInjector failureInjector,
			@Value("#{jobParameters['delayMillis']}") @Nullable Long delayMillis,
			@Value("#{jobParameters['failureRate']}") @Nullable Double failureRate,
			@Value("#{stepExecution.jobExecution.jobInstance.instanceId}") Long jobInstanceId) {
		return new Simulation(delayMillis != null ? delayMillis : 0L, failureRate != null ? failureRate : 0.0,
				jobInstanceId, failureInjector);
	}

}
