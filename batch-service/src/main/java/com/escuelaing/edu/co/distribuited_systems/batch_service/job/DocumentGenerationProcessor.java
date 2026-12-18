package com.escuelaing.edu.co.distribuited_systems.batch_service.job;

import com.escuelaing.edu.co.distribuited_systems.batch_service.document.DocumentGenerator;
import com.escuelaing.edu.co.distribuited_systems.batch_service.document.DocumentType;
import com.escuelaing.edu.co.distribuited_systems.batch_service.dto.EmailNotification;
import io.micrometer.core.instrument.Timer;
import org.springframework.batch.item.ItemProcessor;

/**
 * Segundo processor de la cadena: genera el documento (PDF o HTML) de cada cliente y lo deja en la
 * notificacion para que {@link SmtpEmailItemWriter} lo envie como adjunto.
 * <pre>
 *   reader (Client) → ClientToEmailProcessor → DocumentGenerationProcessor → SmtpEmailItemWriter
 * </pre>
 * Es el mismo trabajo que hace generator-service en la arquitectura de eventos. Si el chunk se reintenta,
 * el documento se vuelve a generar (con otro documentId): coherente con la entrega al menos una vez.
 */
public class DocumentGenerationProcessor implements ItemProcessor<EmailNotification, EmailNotification> {

    private final DocumentGenerator generator;
    private final DocumentType type;
    private final String jobRunId;
    private final Timer generateTimer;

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
