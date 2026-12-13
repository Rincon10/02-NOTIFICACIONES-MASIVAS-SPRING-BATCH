package com.escuelaing.edu.co.distribuited_systems.batch_service.dto;

/** Correo listo para enviar, producido por el processor a partir de un {@link Client}. */
public record EmailNotification(Long clientId, String to, String subject, String body) {
}
