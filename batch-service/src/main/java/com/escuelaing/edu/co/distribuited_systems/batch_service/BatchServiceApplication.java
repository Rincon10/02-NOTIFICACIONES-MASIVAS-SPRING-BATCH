package com.escuelaing.edu.co.distribuited_systems.batch_service;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * Alternativa de procesamiento por lotes (Spring Batch) del sistema de notificaciones masivas.
 * Es independiente de la arquitectura Spring Cloud: lee los destinatarios de la base de datos
 * y envia los correos directamente por SMTP (Mailpit en pruebas).
 *
 * @author Ivan Camilo Rincon Saavedra
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class BatchServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(BatchServiceApplication.class, args);
    }
}
