package com.escuelaing.edu.co.distribuited_systems.batch_service.job;

import com.escuelaing.edu.co.distribuited_systems.batch_service.dto.EmailNotification;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeMessage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.batch.item.Chunk;
import org.springframework.batch.item.ItemWriter;
import org.springframework.mail.MailPreparationException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;

/**
 * Envia todos los correos de un chunk usando una sola conexion SMTP
 * ({@link JavaMailSender#send(MimeMessage...)} reutiliza el transporte para el arreglo).
 * <p>
 * Semantica de entrega: al menos una vez. Si el chunk falla a mitad de envio, Spring Batch
 * reintenta el chunk completo y los correos ya aceptados por el servidor se reenvian.
 */
@Slf4j
public class SmtpEmailItemWriter implements ItemWriter<EmailNotification> {

    private final JavaMailSender mailSender;
    private final String from;

    public SmtpEmailItemWriter(JavaMailSender mailSender, String from) {
        this.mailSender = mailSender;
        this.from = from;
    }

    @Override
    public void write(Chunk<? extends EmailNotification> chunk) {
        MimeMessage[] messages = chunk.getItems().stream().map(this::toMimeMessage).toArray(MimeMessage[]::new);
        mailSender.send(messages);
        log.debug("Chunk de {} correos enviado", messages.length);
    }

    private MimeMessage toMimeMessage(EmailNotification notification) {
        try {
            MimeMessage message = mailSender.createMimeMessage();
            MimeMessageHelper helper = new MimeMessageHelper(message, "UTF-8");
            helper.setFrom(from);
            helper.setTo(notification.to());
            helper.setSubject(notification.subject());
            helper.setText(notification.body(), false);
            message.setHeader("X-Client-Id", String.valueOf(notification.clientId()));
            return message;
        } catch (MessagingException e) {
            throw new MailPreparationException("No se pudo construir el correo del cliente " + notification.clientId(), e);
        }
    }
}
