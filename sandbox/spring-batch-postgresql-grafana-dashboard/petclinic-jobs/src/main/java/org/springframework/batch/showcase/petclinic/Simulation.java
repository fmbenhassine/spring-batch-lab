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

/**
 * Makes a job behave like a real one: it takes some time and, sometimes, it fails.
 */
public class Simulation {

	private final long delayMillis;

	private final double failureRate;

	private final long jobInstanceId;

	private final FailureInjector failureInjector;

	public Simulation(long delayMillis, double failureRate, long jobInstanceId, FailureInjector failureInjector) {
		this.delayMillis = delayMillis;
		this.failureRate = failureRate;
		this.jobInstanceId = jobInstanceId;
		this.failureInjector = failureInjector;
	}

	/**
	 * Call once per processed item: takes {@code delayMillis} and fails with a probability
	 * of {@code failureRate}.
	 */
	public void processItem() {
		sleep(this.delayMillis);
		failIfUnlucky();
	}

	public void failIfUnlucky() {
		if (this.failureRate > 0 && this.failureInjector.shouldFail(this.jobInstanceId, this.failureRate)) {
			throw new SimulatedFailureException("Simulated failure of job instance " + this.jobInstanceId);
		}
	}

	public void sleep(long millis) {
		if (millis <= 0) {
			return;
		}
		try {
			Thread.sleep(millis);
		}
		catch (InterruptedException ex) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("Interrupted while simulating work", ex);
		}
	}

}
