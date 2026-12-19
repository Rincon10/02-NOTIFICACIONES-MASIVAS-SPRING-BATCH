package com.escuelaing.edu.co.distribuited_systems.batch_service.job.writer;

import com.escuelaing.edu.co.distribuited_systems.batch_service.config.NotificationBatchProperties;
import com.escuelaing.edu.co.distribuited_systems.batch_service.document.GeneratedDocument;
import com.escuelaing.edu.co.distribuited_systems.batch_service.dto.EmailNotification;
import jakarta.activation.DataHandler;
import jakarta.mail.MessagingException;
import jakarta.mail.Part;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.util.ByteArrayDataSource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.batch.item.Chunk;
import org.springframework.batch.item.ItemWriter;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mail.MailPreparationException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

/**
 * Envia todos los correos de un chunk usando una sola conexion SMTP
 * ({@link JavaMailSender#send(MimeMessage...)} reutiliza el transporte para el arreglo).
 * Si la notificacion trae documento (lo genera {@code DocumentGenerationProcessor}), va como adjunto.
 * <p>
 * Semantica de entrega: al menos una vez. Si el chunk falla a mitad de envio, Spring Batch
 * reintenta el chunk completo y los correos ya aceptados por el servidor se reenvian.
 */
@Slf4j
@Component
public class SmtpEmailItemWriter implements ItemWriter<EmailNotification> {

    private final JavaMailSender mailSender;
    private final String from;

    @Autowired
    public SmtpEmailItemWriter(JavaMailSender mailSender, NotificationBatchProperties properties) {
        this(mailSender, properties.mail().from());
    }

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
            GeneratedDocument document = notification.document();
            MimeMessageHelper helper = new MimeMessageHelper(message, document != null, "UTF-8");
            helper.setFrom(from);
            helper.setTo(notification.to());
            helper.setSubject(notification.subject());
            helper.setText(notification.body(), false);
            if (document != null) {
                helper.getRootMimeMultipart().addBodyPart(attachment(document));
            }
            message.setHeader("X-Client-Id", String.valueOf(notification.clientId()));
            return message;
        } catch (MessagingException e) {
            throw new MailPreparationException("No se pudo construir el correo del cliente " + notification.clientId(), e);
        }
    }

    /**
     * Adjunto con Content-Transfer-Encoding base64 forzado. El PDF generado es ASCII puro y, si JavaMail lo
     * enviara como texto, el transporte SMTP convertiria los saltos de linea a CRLF y desplazaria los offsets
     * de la tabla xref: el PDF llegaria corrupto.
     */
    private MimeBodyPart attachment(GeneratedDocument document) throws MessagingException {
        MimeBodyPart part = new MimeBodyPart();
        part.setDataHandler(new DataHandler(new ByteArrayDataSource(document.content(), document.mimeType())));
        part.setFileName(document.fileName());
        part.setDisposition(Part.ATTACHMENT);
        part.setHeader("Content-Transfer-Encoding", "base64");
        return part;
    }
}
