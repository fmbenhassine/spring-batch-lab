package org.springframework.batch;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.batch.core.job.JobInstance;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class BatchService {

    private final JobRepository jobRepository;

    public BatchService(JobRepository jobRepository) {
        this.jobRepository = jobRepository;
    }

    @Tool(description = "Get Spring Batch job names")
    public List<String> getJobNames() {
        return jobRepository.getJobNames();
    }

    @Tool(description = "Get the status of the last Spring Batch job execution for a given job name")
    public String getJobExecutionStatus(@ToolParam(description = "The job name (eg job1)") String jobName) {
        JobInstance lastJobInstance = jobRepository.getLastJobInstance(jobName);
        return jobRepository.getLastJobExecution(lastJobInstance).getStatus().toString();
    }

}
