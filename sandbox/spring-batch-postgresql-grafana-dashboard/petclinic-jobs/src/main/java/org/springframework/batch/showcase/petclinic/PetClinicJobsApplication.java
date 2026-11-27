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

import java.time.ZoneId;
import java.time.ZoneOffset;

import org.springframework.batch.core.configuration.annotation.EnableBatchProcessing;
import org.springframework.batch.core.configuration.annotation.EnableJdbcJobRepository;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.PropertySource;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * Runs a few PetClinic jobs at random intervals, against a JDBC job repository backed by
 * PostgreSQL, to generate the job repository metadata displayed by the Grafana dashboard.
 */
@Configuration
@EnableBatchProcessing
@EnableJdbcJobRepository
@EnableScheduling
@PropertySource("classpath:application.properties")
@Import({ InfrastructureConfiguration.class, SimulationConfiguration.class, OwnersExportJobConfiguration.class,
		VaccinationRemindersJobConfiguration.class, VisitsReportJobConfiguration.class, TrafficGenerator.class })
public class PetClinicJobsApplication {

	public static void main(String[] args) {
		requireUtc();
		AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext(
				PetClinicJobsApplication.class);
		context.registerShutdownHook();
	}

	/**
	 * Spring Batch stores {@code LocalDateTime.now()}, that is the JVM's local time, in
	 * {@code TIMESTAMP WITHOUT TIME ZONE} columns, and Grafana reads such values as UTC. With
	 * any other JVM time zone, every timestamp on the dashboard would be shifted.
	 */
	private static void requireUtc() {
		ZoneId zone = ZoneId.systemDefault();
		if (!ZoneOffset.UTC.equals(zone.normalized())) {
			throw new IllegalStateException("The JVM time zone is '" + zone + "' but it must be UTC, otherwise the "
					+ "timestamps of the job repository would be shifted on the Grafana dashboard. "
					+ "Start the application with TZ=UTC, for example: TZ=UTC ./mvnw compile exec:java");
		}
	}

}
