package com.escuelaing.edu.co.distribuited_systems.batch_service.job.processor;

import com.escuelaing.edu.co.distribuited_systems.batch_service.document.DocumentGenerator;
import com.escuelaing.edu.co.distribuited_systems.batch_service.document.DocumentType;
import com.escuelaing.edu.co.distribuited_systems.batch_service.dto.EmailNotification;
import com.escuelaing.edu.co.distribuited_systems.batch_service.job.writer.SmtpEmailItemWriter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.item.ItemProcessor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Segundo processor de la cadena: genera el documento (PDF o HTML) de cada cliente y lo deja en la
 * notificacion para que {@link SmtpEmailItemWriter} lo envie como adjunto.
 * <pre>
 *   reader (Client) → ClientToEmailProcessor → DocumentGenerationProcessor → SmtpEmailItemWriter
 * </pre>
 * Es el mismo trabajo que hace generator-service en la arquitectura de eventos. Si el chunk se reintenta,
 * el documento se vuelve a generar (con otro documentId): coherente con la entrega al menos una vez.
 * <p>
 * Es {@code @StepScope} porque el tipo de documento y el {@code run.id} son parametros del job.
 * El tiempo de cada generacion se publica en la metrica {@value #METRIC}.
 */
@Component
@StepScope
public class DocumentGenerationProcessor implements ItemProcessor<EmailNotification, EmailNotification> {

    public static final String METRIC = "notifications.document.generate";

    private final DocumentGenerator generator;
    private final DocumentType type;
    private final String jobRunId;
    private final Timer generateTimer;

    @Autowired
    public DocumentGenerationProcessor(DocumentGenerator generator, MeterRegistry meterRegistry,
                                       @Value("#{jobParameters['documentType']}") String documentType,
                                       @Value("#{jobParameters['run.id']}") String runId) {
        this(generator, documentType == null ? null : DocumentType.parse(documentType).orElse(null), runId,
                Timer.builder(METRIC).publishPercentiles(0.5, 0.95, 0.99).register(meterRegistry));
    }

    /**
     * @param type     tipo a generar; null significa enviar sin adjunto (el item pasa intacto)
     * @param jobRunId identificador de la ejecucion, queda impreso en el documento como Request ID
     */
    public DocumentGenerationProcessor(DocumentGenerator generator, DocumentType type, String jobRunId,
                                       Timer generateTimer) {
        this.generator = generator;
        this.type = type;
        this.jobRunId = jobRunId;
        this.generateTimer = generateTimer;
    }

    @Override
    public EmailNotification process(EmailNotification notification) {
        if (type == null) {
            return notification;
        }
        return notification.withDocument(
                generateTimer.record(() -> generator.generate(type, notification.to(), jobRunId)));
    }
}
