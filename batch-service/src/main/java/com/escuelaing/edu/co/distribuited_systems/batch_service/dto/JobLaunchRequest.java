package com.escuelaing.edu.co.distribuited_systems.batch_service.dto;

/**
 * Parametros opcionales para lanzar el job.
 *
 * @param minId      primer id de cliente a procesar (por defecto el menor de la tabla)
 * @param maxId      ultimo id de cliente a procesar (por defecto el mayor de la tabla)
 * @param gridSize   numero de particiones que se ejecutan en paralelo en esta instancia
 * @param shardIndex indice de esta instancia (0..shardCount-1) cuando varias instancias se reparten el rango
 * @param shardCount total de instancias que se reparten el rango
 * @param documentType documento que se genera y adjunta a cada correo: PDF, HTML o NONE
 *                     (por defecto {@code batch.document-type})
 */
public record JobLaunchRequest(Long minId, Long maxId, Integer gridSize, Integer shardIndex, Integer shardCount,
                               String documentType) {

    public JobLaunchRequest(Long minId, Long maxId, Integer gridSize, Integer shardIndex, Integer shardCount) {
        this(minId, maxId, gridSize, shardIndex, shardCount, null);
    }

    public static JobLaunchRequest empty() {
        return new JobLaunchRequest(null, null, null, null, null, null);
    }
}
