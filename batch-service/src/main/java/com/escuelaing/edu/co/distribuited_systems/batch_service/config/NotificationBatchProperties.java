package com.escuelaing.edu.co.distribuited_systems.batch_service.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Parametros del job ({@code batch.*}). Ver application.properties para su efecto.
 */
@ConfigurationProperties(prefix = "batch")
public record NotificationBatchProperties(
        int chunkSize,
        int maxThreads,
        int defaultGridSize,
        int mailRetryLimit,
        String documentType,
        Mail mail) {

    public record Mail(String from, String subject) {
    }
}
