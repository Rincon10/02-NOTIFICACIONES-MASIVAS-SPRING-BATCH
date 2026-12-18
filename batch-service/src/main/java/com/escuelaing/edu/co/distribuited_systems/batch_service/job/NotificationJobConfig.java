package com.escuelaing.edu.co.distribuited_systems.batch_service.job;

import com.escuelaing.edu.co.distribuited_systems.batch_service.config.NotificationBatchProperties;
import com.escuelaing.edu.co.distribuited_systems.batch_service.document.DocumentGenerator;
import com.escuelaing.edu.co.distribuited_systems.batch_service.document.DocumentType;
import com.escuelaing.edu.co.distribuited_systems.batch_service.dto.Client;
import com.escuelaing.edu.co.distribuited_systems.batch_service.dto.EmailNotification;
import org.springframework.batch.core.Job;
import org.springframework.batch.core.Step;
import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.core.job.builder.JobBuilder;
import org.springframework.batch.core.launch.JobLauncher;
import org.springframework.batch.core.launch.support.TaskExecutorJobLauncher;
import org.springframework.batch.core.repository.JobRepository;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.batch.core.step.builder.StepBuilder;
import org.springframework.batch.item.ItemProcessor;
import org.springframework.batch.item.support.CompositeItemProcessor;
import org.springframework.batch.item.database.JdbcPagingItemReader;
import org.springframework.batch.item.database.Order;
import org.springframework.batch.item.database.builder.JdbcPagingItemReaderBuilder;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.SimpleAsyncTaskExecutor;
import org.springframework.core.task.TaskExecutor;
import org.springframework.jdbc.core.DataClassRowMapper;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.retry.backoff.ExponentialBackOffPolicy;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.transaction.PlatformTransactionManager;

import javax.sql.DataSource;
import java.util.List;
import java.util.Map;

/**
 * Job {@code notificationJob}:
 * <pre>
 *   notificationManagerStep (particionado local)
 *      ├─ notificationWorkerStep:partition0  ── reader(ids a..b) → processors → writer SMTP
 *      ├─ notificationWorkerStep:partition1
 *      └─ ...                                   (gridSize particiones, en paralelo)
 * </pre>
 * Cada particion es un step chunk-oriented con su propio estado en BATCH_STEP_EXECUTION, de modo
 * que un reinicio retoma solo las particiones que no terminaron, desde el ultimo chunk confirmado.
 * <p>
 * Processors encadenados: {@link ClientToEmailProcessor} arma el correo y {@link DocumentGenerationProcessor}
 * genera el PDF que el writer envia como adjunto (parametro del job {@code documentType}).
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
                                       JdbcPagingItemReader<Client> clientReader,
                                       ItemProcessor<Client, EmailNotification> notificationProcessor,
                                       NotificationBatchProperties properties,
                                       JavaMailSender mailSender) {
        ExponentialBackOffPolicy backOff = new ExponentialBackOffPolicy();
        backOff.setInitialInterval(500);
        backOff.setMultiplier(2.0);
        backOff.setMaxInterval(5000);

        return new StepBuilder(WORKER_STEP, jobRepository)
                .<Client, EmailNotification>chunk(properties.chunkSize(), transactionManager)
                .reader(clientReader)
                .processor(notificationProcessor)
                .writer(new SmtpEmailItemWriter(mailSender, properties.mail().from()))
                // Fallos transitorios del SMTP: se reintenta el chunk. Si persisten, el step
                // falla (no se omiten correos) y el job se puede reiniciar desde ese punto.
                .faultTolerant()
                .retry(MailException.class)
                .retryLimit(properties.mailRetryLimit())
                .backOffPolicy(backOff)
                .build();
    }

    /** Cliente → correo → correo con documento adjunto. */
    @Bean
    @StepScope
    public CompositeItemProcessor<Client, EmailNotification> notificationProcessor(
            NotificationBatchProperties properties,
            DocumentGenerator documentGenerator,
            Timer documentGenerateTimer,
            @Value("#{jobParameters['documentType']}") String documentType,
            @Value("#{jobParameters['run.id']}") String runId) {
        DocumentType type = documentType == null ? null : DocumentType.parse(documentType).orElse(null);
        return new CompositeItemProcessor<>(List.of(
                new ClientToEmailProcessor(properties),
                new DocumentGenerationProcessor(documentGenerator, type, runId, documentGenerateTimer)));
    }

    @Bean
    public Timer documentGenerateTimer(MeterRegistry meterRegistry) {
        return Timer.builder("notifications.document.generate").publishPercentiles(0.5, 0.95, 0.99)
                .register(meterRegistry);
    }

    @Bean
    @StepScope
    public ClientIdRangePartitioner clientIdRangePartitioner(
            @Value("#{jobParameters['minId']}") Long minId,
            @Value("#{jobParameters['maxId']}") Long maxId,
            @Value("#{jobParameters['gridSize']}") Long gridSize) {
        return new ClientIdRangePartitioner(minId, maxId, gridSize.intValue());
    }

    @Bean
    @StepScope
    public JdbcPagingItemReader<Client> clientReader(
            DataSource dataSource,
            NotificationBatchProperties properties,
            @Value("#{stepExecutionContext['minId']}") Long minId,
            @Value("#{stepExecutionContext['maxId']}") Long maxId) {
        return new JdbcPagingItemReaderBuilder<Client>()
                .name("clientReader")
                .dataSource(dataSource)
                .selectClause("SELECT id, name, email")
                .fromClause("FROM client")
                .whereClause("WHERE id >= :minId AND id <= :maxId")
                .parameterValues(Map.of("minId", minId, "maxId", maxId))
                .sortKeys(Map.of("id", Order.ASCENDING))
                .pageSize(properties.chunkSize())
                .rowMapper(new DataClassRowMapper<>(Client.class))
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
