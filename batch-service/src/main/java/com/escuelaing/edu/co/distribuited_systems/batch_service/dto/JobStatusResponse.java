package com.escuelaing.edu.co.distribuited_systems.batch_service.dto;

import java.time.LocalDateTime;
import java.util.Map;

/**
 * Estado de una ejecucion del job, agregando los contadores de todas sus particiones.
 * {@code writeCount} = correos aceptados por el servidor SMTP.
 */
public record JobStatusResponse(
        Long executionId,
        String status,
        String exitCode,
        Map<String, Object> parameters,
        LocalDateTime startTime,
        LocalDateTime endTime,
        long durationMs,
        int partitions,
        long readCount,
        long writeCount,
        long filterCount,
        long skipCount,
        long rollbackCount,
        double emailsPerSecond,
        String failure) {
}
