package com.escuelaing.edu.co.distribuited_systems.batch_service.job;

import com.escuelaing.edu.co.distribuited_systems.batch_service.config.NotificationBatchProperties;
import com.escuelaing.edu.co.distribuited_systems.batch_service.dto.Client;
import com.escuelaing.edu.co.distribuited_systems.batch_service.dto.EmailNotification;
import com.escuelaing.edu.co.distribuited_systems.batch_service.job.partition.ClientIdRangePartitioner;
import com.escuelaing.edu.co.distribuited_systems.batch_service.job.processor.NotificationItemProcessor;
import com.escuelaing.edu.co.distribuited_systems.batch_service.job.reader.ClientRangeItemReader;
import com.escuelaing.edu.co.distribuited_systems.batch_service.job.retry.MailRetryBackOffPolicy;
import com.escuelaing.edu.co.distribuited_systems.batch_service.job.writer.SmtpEmailItemWriter;
import org.springframework.batch.core.Job;
import org.springframework.batch.core.Step;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.launch.JobLauncher;
import org.springframework.batch.core.launch.support.TaskExecutorJobLauncher;
import org.springframework.batch.core.repository.JobRepository;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.core.task.TaskExecutor;
import org.springframework.mail.MailException;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.PlatformTransactionManager;

/**
 * Ensambla el job {@code notificationJob} a partir de sus piezas, que viven cada una en su paquete:
 * <pre>
 *   notificationManagerStep (particionado local, {@link ClientIdRangePartitioner})
 *      ├─ notificationWorkerStep:partition0  ── {@link ClientRangeItemReader} → {@link NotificationItemProcessor} → {@link SmtpEmailItemWriter}
 *      ├─ notificationWorkerStep:partition1
 *      └─ ...                                   (gridSize particiones, en paralelo)
 * </pre>
 * Cada particion es un step chunk-oriented con su propio estado en BATCH_STEP_EXECUTION, de modo
 * que un reinicio retoma solo las particiones que no terminaron, desde el ultimo chunk confirmado.
 * Aqui solo se decide como se conectan: tamano del chunk, reintentos ({@link MailRetryBackOffPolicy}),
 * hilos de las particiones y lanzamiento asincrono.
 */
@Configuration
public class NotificationJobConfig {

    public static final String JOB_NAME = "notificationJob";
    public static final String WORKER_STEP = "notificationWorkerStep";

    @Bean
    public Job notificationJob(JobRepository jobRepository, Step notificationManagerStep) {
        return new JobBuilder(JOB_NAME, jobRepository)
                .start(notificationManagerStep)
                .build();
    }

    @Bean
    public Step notificationManagerStep(JobRepository jobRepository,
                                        ClientIdRangePartitioner partitioner,
                                        Step notificationWorkerStep,
                                        @Qualifier("partitionTaskExecutor") TaskExecutor partitionTaskExecutor,
                                        NotificationBatchProperties properties) {
        return new StepBuilder("notificationManagerStep", jobRepository)
                .partitioner(WORKER_STEP, partitioner)
                .step(notificationWorkerStep)
                .gridSize(properties.defaultGridSize())
                .taskExecutor(partitionTaskExecutor)
                .build();
    }

    @Bean
    public Step notificationWorkerStep(JobRepository jobRepository,
                                       PlatformTransactionManager transactionManager,
                                       ClientRangeItemReader reader,
                                       NotificationItemProcessor processor,
                                       SmtpEmailItemWriter writer,
                                       MailRetryBackOffPolicy backOffPolicy,
                                       NotificationBatchProperties properties) {
        return new StepBuilder(WORKER_STEP, jobRepository)
                .<Client, EmailNotification>chunk(properties.chunkSize(), transactionManager)
                .reader(reader)
                .processor(processor)
                .writer(writer)
                // Fallos transitorios del SMTP: se reintenta el chunk. Si persisten, el step
                // falla (no se omiten correos) y el job se puede reiniciar desde ese punto.
                .faultTolerant()
                .retry(MailException.class)
                .retryLimit(properties.mailRetryLimit())
                .backOffPolicy(backOffPolicy)
                .build();
    }

    /** Hilos que ejecutan las particiones. Su tamano es el techo real de paralelismo. */
    @Bean
    public ThreadPoolTaskExecutor partitionTaskExecutor(NotificationBatchProperties properties) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(properties.maxThreads());
        executor.setMaxPoolSize(properties.maxThreads());
        executor.setThreadNamePrefix("partition-");
        executor.initialize();
        return executor;
    }

    /** Lanza el job en segundo plano: la API responde 202 y el progreso se consulta aparte. */
    @Bean
    public JobLauncher asyncJobLauncher(JobRepository jobRepository) throws Exception {
        TaskExecutorJobLauncher launcher = new TaskExecutorJobLauncher();
        launcher.setJobRepository(jobRepository);
        launcher.setTaskExecutor(new SimpleAsyncTaskExecutor("job-"));
        launcher.afterPropertiesSet();
        return launcher;
    }
}
