package com.escuelaing.edu.co.distribuited_systems.batch_service.service;

import com.escuelaing.edu.co.distribuited_systems.batch_service.config.NotificationBatchProperties;
import com.escuelaing.edu.co.distribuited_systems.batch_service.document.DocumentType;
import com.escuelaing.edu.co.distribuited_systems.batch_service.dto.JobLaunchRequest;
import com.escuelaing.edu.co.distribuited_systems.batch_service.dto.JobStatusResponse;
import org.springframework.batch.core.BatchStatus;
import org.springframework.batch.core.Job;
import org.springframework.batch.core.JobExecution;
import org.springframework.batch.core.JobParameters;
import org.springframework.batch.core.JobParametersBuilder;
import org.springframework.batch.core.StepExecution;
import org.springframework.batch.core.explore.JobExplorer;
import org.springframework.batch.core.launch.JobLauncher;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

import static com.escuelaing.edu.co.distribuited_systems.batch_service.job.NotificationJobConfig.WORKER_STEP;

/**
 * Lanza, consulta y reinicia el job de notificaciones.
 */
@Service
public class NotificationJobService {

    private static final int MAX_GRID_SIZE = 256;

    private final JobLauncher asyncJobLauncher;
    private final Job notificationJob;
    private final JobExplorer jobExplorer;
    private final ClientSeedService clientSeedService;
    private final NotificationBatchProperties properties;

    public NotificationJobService(@Qualifier("asyncJobLauncher") JobLauncher asyncJobLauncher,
                                  Job notificationJob,
                                  JobExplorer jobExplorer,
                                  ClientSeedService clientSeedService,
                                  NotificationBatchProperties properties) {
        this.asyncJobLauncher = asyncJobLauncher;
        this.notificationJob = notificationJob;
        this.jobExplorer = jobExplorer;
        this.clientSeedService = clientSeedService;
        this.properties = properties;
    }

    public JobStatusResponse launch(JobLaunchRequest request) throws Exception {
        long[] range = resolveRange(request);
        int gridSize = request.gridSize() == null ? properties.defaultGridSize() : request.gridSize();
        if (gridSize < 1 || gridSize > MAX_GRID_SIZE) {
            throw new IllegalArgumentException("gridSize debe estar entre 1 y " + MAX_GRID_SIZE);
        }
        String documentType = resolveDocumentType(request);
        JobParameters parameters = new JobParametersBuilder()
                .addLong("minId", range[0])
                .addLong("maxId", range[1])
                .addLong("gridSize", (long) gridSize)
                .addString("documentType", documentType)
                .addString("run.id", UUID.randomUUID().toString())
                .toJobParameters();
        JobExecution execution = asyncJobLauncher.run(notificationJob, parameters);
        return toStatus(execution);
    }

    /**
     * Reinicia una ejecucion FAILED o STOPPED relanzando la misma instancia (mismos parametros).
     * Spring Batch omite las particiones COMPLETED y retoma las demas desde su ultimo commit.
     */
    public JobStatusResponse restart(long executionId) throws Exception {
        JobExecution previous = find(executionId);
        if (previous.getStatus() != BatchStatus.FAILED && previous.getStatus() != BatchStatus.STOPPED) {
            throw new IllegalStateException("Solo se reinician ejecuciones FAILED o STOPPED; estado actual: "
                    + previous.getStatus());
        }
        return toStatus(asyncJobLauncher.run(notificationJob, previous.getJobParameters()));
    }

    public JobStatusResponse status(long executionId) {
        return toStatus(find(executionId));
    }

    private JobExecution find(long executionId) {
        JobExecution execution = jobExplorer.getJobExecution(executionId);
        if (execution == null) {
            throw new JobExecutionNotFoundException(executionId);
        }
        return execution;
    }

    /** PDF, HTML o NONE. Queda como parametro del job, asi un reinicio genera el mismo tipo de documento. */
    private String resolveDocumentType(JobLaunchRequest request) {
        String value = request.documentType() != null ? request.documentType() : properties.documentType();
        if (value == null || value.isBlank() || "NONE".equalsIgnoreCase(value.trim())) {
            return "NONE";
        }
        return DocumentType.parse(value)
                .map(DocumentType::name)
                .orElseThrow(() -> new IllegalArgumentException(
                        "documentType no soportado: " + value.trim().toUpperCase(Locale.ROOT) + " (use PDF, HTML o NONE)"));
    }

    private long[] resolveRange(JobLaunchRequest request) {
        long[] tableRange = clientSeedService.idRange();
        if (tableRange == null) {
            throw new IllegalStateException("La tabla client esta vacia: use POST /api/clients/seed primero");
        }
        long min = request.minId() != null ? request.minId() : tableRange[0];
        long max = request.maxId() != null ? request.maxId() : tableRange[1];
        if (max < min) {
            throw new IllegalArgumentException("maxId debe ser mayor o igual que minId");
        }
        if (request.shardCount() != null && request.shardCount() > 1) {
            int count = request.shardCount();
            int index = request.shardIndex() == null ? 0 : request.shardIndex();
            if (index < 0 || index >= count) {
                throw new IllegalArgumentException("shardIndex debe estar entre 0 y shardCount-1");
            }
            long total = max - min + 1;
            long size = (total + count - 1) / count;
            long shardMin = min + index * size;
            long shardMax = Math.min(shardMin + size - 1, max);
            if (shardMin > max) {
                throw new IllegalArgumentException("El shard " + index + " no tiene registros");
            }
            return new long[]{shardMin, shardMax};
        }
        return new long[]{min, max};
    }

    private JobStatusResponse toStatus(JobExecution execution) {
        List<StepExecution> partitions = execution.getStepExecutions().stream()
                .filter(step -> step.getStepName().startsWith(WORKER_STEP + ":"))
                .toList();
        long read = partitions.stream().mapToLong(StepExecution::getReadCount).sum();
        long write = partitions.stream().mapToLong(StepExecution::getWriteCount).sum();
        long filter = partitions.stream().mapToLong(StepExecution::getFilterCount).sum();
        long skip = partitions.stream().mapToLong(StepExecution::getSkipCount).sum();
        long rollback = partitions.stream().mapToLong(StepExecution::getRollbackCount).sum();

        LocalDateTime start = execution.getStartTime();
        LocalDateTime end = execution.getEndTime();
        long durationMs = start == null ? 0
                : Duration.between(start, end != null ? end : LocalDateTime.now()).toMillis();
        double perSecond = durationMs == 0 ? 0 : write * 1000.0 / durationMs;

        Map<String, Object> parameters = new LinkedHashMap<>();
        execution.getJobParameters().getParameters().forEach((key, value) -> parameters.put(key, value.getValue()));

        String failure = execution.getAllFailureExceptions().stream()
                .map(Throwable::getMessage).findFirst().orElse(null);

        return new JobStatusResponse(execution.getId(), execution.getStatus().name(),
                execution.getExitStatus().getExitCode(), parameters, start, end, durationMs,
                partitions.size(), read, write, filter, skip, rollback,
                Math.round(perSecond * 100.0) / 100.0, failure);
    }

    public static class JobExecutionNotFoundException extends RuntimeException {
        public JobExecutionNotFoundException(long id) {
            super("No existe la ejecucion " + id);
        }
    }
}
