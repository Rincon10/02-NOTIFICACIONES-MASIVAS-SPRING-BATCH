package com.escuelaing.edu.co.distribuited_systems.batch_service.dto;

import com.escuelaing.edu.co.distribuited_systems.batch_service.document.GeneratedDocument;

/**
 * Correo listo para enviar, producido por los processors a partir de un {@link Client}.
 *
 * @param document documento adjunto generado por {@code DocumentGenerationProcessor}; null si va sin adjunto
 */
public record EmailNotification(Long clientId, String to, String subject, String body, GeneratedDocument document) {

    public EmailNotification(Long clientId, String to, String subject, String body) {
        this(clientId, to, subject, body, null);
    }

    public EmailNotification withDocument(GeneratedDocument generated) {
        return new EmailNotification(clientId, to, subject, body, generated);
    }
}
