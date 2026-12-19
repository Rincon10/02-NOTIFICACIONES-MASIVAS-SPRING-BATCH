package com.escuelaing.edu.co.distribuited_systems.batch_service.job.processor;

import com.escuelaing.edu.co.distribuited_systems.batch_service.config.NotificationBatchProperties;
import com.escuelaing.edu.co.distribuited_systems.batch_service.dto.Client;
import com.escuelaing.edu.co.distribuited_systems.batch_service.dto.EmailNotification;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import lombok.extern.slf4j.Slf4j;
import org.springframework.batch.item.ItemProcessor;
import org.springframework.stereotype.Component;

/**
 * Transforma un cliente en el correo a enviar. Los correos con direccion invalida se filtran
 * (devolver null) y quedan contabilizados en {@code filterCount}, en lugar de hacer fallar el chunk.
 */
@Slf4j
@Component
public class ClientToEmailProcessor implements ItemProcessor<Client, EmailNotification> {

    private final NotificationBatchProperties properties;

    public ClientToEmailProcessor(NotificationBatchProperties properties) {
        this.properties = properties;
    }

    @Override
    public EmailNotification process(Client client) {
        if (!isValid(client.email())) {
            log.warn("Cliente {} con correo invalido '{}': se omite", client.id(), client.email());
            return null;
        }
        String body = "Estimado(a) " + client.name() + ",\n\n"
                + "Su factura No. " + client.id() + " ya se encuentra disponible.\n\n"
                + "Este es un mensaje automatico, por favor no responder.";
        return new EmailNotification(client.id(), client.email(), properties.mail().subject(), body);
    }

    private boolean isValid(String email) {
        if (email == null || email.isBlank()) {
            return false;
        }
        try {
            new InternetAddress(email, true).validate();
            return true;
        } catch (AddressException e) {
            return false;
        }
    }
}
