package com.escuelaing.edu.co.distribuited_systems.batch_service.job.processor;

import com.escuelaing.edu.co.distribuited_systems.batch_service.dto.Client;
import com.escuelaing.edu.co.distribuited_systems.batch_service.dto.EmailNotification;
import org.springframework.batch.core.configuration.annotation.StepScope;
import org.springframework.batch.item.support.CompositeItemProcessor;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Processor del worker step: encadena los dos processors.
 * <pre>
 *   Client → ClientToEmailProcessor → EmailNotification → DocumentGenerationProcessor → EmailNotification + PDF
 * </pre>
 * Si el primero filtra el cliente (devuelve null), el segundo no se ejecuta y el item cuenta en {@code filterCount}.
 * Es {@code @StepScope} porque {@link DocumentGenerationProcessor} depende de los parametros del job.
 */
@Component
@StepScope
public class NotificationItemProcessor extends CompositeItemProcessor<Client, EmailNotification> {

    public NotificationItemProcessor(ClientToEmailProcessor toEmail, DocumentGenerationProcessor documentGeneration) {
        super(List.of(toEmail, documentGeneration));
    }
}
