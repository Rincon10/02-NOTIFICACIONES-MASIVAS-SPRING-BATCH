package com.escuelaing.edu.co.distribuited_systems.batch_service.job.retry;

import org.springframework.retry.backoff.ExponentialBackOffPolicy;
import org.springframework.stereotype.Component;

/**
 * Espera entre reintentos de un chunk cuando el SMTP falla ({@code MailException}): exponencial,
 * empieza en {@value #INITIAL_INTERVAL_MS} ms, se multiplica por {@value #MULTIPLIER} en cada intento y nunca
 * pasa de {@value #MAX_INTERVAL_MS} ms. Con el limite por defecto de 3 intentos, las esperas son 0,5 s y 1 s.
 * <p>
 * Crecer la espera evita insistir sobre un servidor que ya esta saturado; el tope evita esperas absurdas si se
 * sube {@code batch.mail-retry-limit}. La politica solo guarda su configuracion (el estado de cada reintento vive
 * en el contexto que crea {@code start()}), asi que una sola instancia sirve para todas las particiones.
 * Evidencia del comportamiento: docs/RESILIENCIA.md.
 */
@Component
public class MailRetryBackOffPolicy extends ExponentialBackOffPolicy {

    public static final long INITIAL_INTERVAL_MS = 500;
    public static final double MULTIPLIER = 2.0;
    public static final long MAX_INTERVAL_MS = 5000;

    public MailRetryBackOffPolicy() {
        setInitialInterval(INITIAL_INTERVAL_MS);
        setMultiplier(MULTIPLIER);
        setMaxInterval(MAX_INTERVAL_MS);
    }
}
