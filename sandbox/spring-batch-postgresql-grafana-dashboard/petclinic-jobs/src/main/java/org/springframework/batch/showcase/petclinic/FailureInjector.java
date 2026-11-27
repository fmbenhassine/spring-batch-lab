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

import java.util.Random;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Decides when to inject a failure. A job instance fails at most once: when it is
 * restarted, it runs normally, as if the cause of the failure had been fixed.
 */
public class FailureInjector {

	private final Set<Long> failedJobInstances = ConcurrentHashMap.newKeySet();

	private final Random random = new Random();

	public boolean shouldFail(long jobInstanceId, double failureRate) {
		return this.random.nextDouble() < failureRate && this.failedJobInstances.add(jobInstanceId);
	}

}
