package com.escuelaing.edu.co.distribuited_systems.batch_service;

import com.escuelaing.edu.co.distribuited_systems.batch_service.dto.JobLaunchRequest;
import com.escuelaing.edu.co.distribuited_systems.batch_service.dto.JobStatusResponse;
import com.escuelaing.edu.co.distribuited_systems.batch_service.service.ClientSeedService;
import com.escuelaing.edu.co.distribuited_systems.batch_service.service.NotificationJobService;
import com.icegreen.greenmail.configuration.GreenMailConfiguration;
import com.icegreen.greenmail.junit5.GreenMailExtension;
import com.icegreen.greenmail.util.ServerSetup;
import jakarta.mail.BodyPart;
import jakarta.mail.Part;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.io.IOException;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Pruebas de punta a punta del job sobre H2 y un SMTP en memoria (GreenMail): no requieren
 * Docker, PostgreSQL ni Mailpit, por lo que corren en local, CI o entornos de Claude Code.
 */
@SpringBootTest
@ActiveProfiles("h2")
class NotificationJobIntegrationTests {

    private static final int SMTP_PORT = freePort();

    @RegisterExtension
    static GreenMailExtension greenMail = new GreenMailExtension(
            new ServerSetup(SMTP_PORT, "127.0.0.1", ServerSetup.PROTOCOL_SMTP))
            .withConfiguration(GreenMailConfiguration.aConfig().withDisabledAuthentication());

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.mail.host", () -> "127.0.0.1");
        registry.add("spring.mail.port", () -> SMTP_PORT);
        registry.add("batch.chunk-size", () -> 10);
        registry.add("batch.mail-retry-limit", () -> 2);
    }

    @Autowired
    private ClientSeedService seedService;

    @Autowired
    private NotificationJobService jobService;

    @Test
    void sendsOneEmailPerClientAcrossPartitions() throws Exception {
        seedService.seed(105, "mailpit.test", true);

        JobStatusResponse status = awaitEnd(jobService.launch(new JobLaunchRequest(null, null, 4, null, null)));

        assertThat(status.status()).isEqualTo("COMPLETED");
        assertThat(status.partitions()).isEqualTo(4);
        assertThat(status.readCount()).isEqualTo(105);
        assertThat(status.writeCount()).isEqualTo(105);
        assertThat(recipients()).hasSize(105).contains("cliente1@mailpit.test", "cliente105@mailpit.test");
    }

    @Test
    void shardsSplitTheRangeWithoutOverlap() throws Exception {
        seedService.seed(30, "mailpit.test", true);

        JobStatusResponse shard0 = awaitEnd(jobService.launch(new JobLaunchRequest(null, null, 2, 0, 2)));
        JobStatusResponse shard1 = awaitEnd(jobService.launch(new JobLaunchRequest(null, null, 2, 1, 2)));

        assertThat(shard0.writeCount() + shard1.writeCount()).isEqualTo(30);
        assertThat(recipients()).hasSize(30);
        assertThat(greenMail.getReceivedMessages()).hasSize(30);
    }

    @Test
    void failsWhenSmtpIsDownAndRestartResumesPendingPartitions() throws Exception {
        seedService.seed(40, "mailpit.test", true);
        greenMail.stop();

        JobStatusResponse failed = awaitEnd(jobService.launch(new JobLaunchRequest(null, null, 2, null, null)));
        assertThat(failed.status()).isEqualTo("FAILED");
        assertThat(failed.writeCount()).isZero();

        greenMail.start();
        JobStatusResponse restarted = awaitEnd(jobService.restart(failed.executionId()));

        assertThat(restarted.status()).isEqualTo("COMPLETED");
        assertThat(restarted.writeCount()).isEqualTo(40);
        assertThat(recipients()).hasSize(40);
    }

    @Test
    void generatesPdfAndSendsItAsAttachment() throws Exception {
        seedService.seed(25, "mailpit.test", true);

        JobStatusResponse status = awaitEnd(jobService.launch(new JobLaunchRequest(null, null, 2, null, null, "PDF")));

        assertThat(status.status()).isEqualTo("COMPLETED");
        assertThat(status.parameters()).containsEntry("documentType", "PDF");
        MimeMessage[] messages = greenMail.getReceivedMessages();
        assertThat(messages).hasSize(25);
        for (MimeMessage message : messages) {
            BodyPart attachment = attachmentOf(message);
            assertThat(attachment.getFileName()).matches("document-[0-9a-f-]{36}\\.pdf");
            String pdf = new String(attachment.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
            // Los offsets de la tabla xref deben apuntar al objeto exacto: prueba que el PDF llego intacto.
            int xref = Integer.parseInt(pdf.substring(pdf.indexOf("startxref\n") + 10, pdf.indexOf("\n%%EOF")));
            assertThat(pdf.substring(xref)).startsWith("xref\n");
            assertThat(pdf).startsWith("%PDF-1.4")
                    .contains("Customer ID: " + message.getAllRecipients()[0].toString());
        }
    }

    @Test
    void noneSendsEmailsWithoutAttachment() throws Exception {
        seedService.seed(10, "mailpit.test", true);

        JobStatusResponse status = awaitEnd(jobService.launch(new JobLaunchRequest(null, null, 1, null, null, "NONE")));

        assertThat(status.status()).isEqualTo("COMPLETED");
        assertThat(greenMail.getReceivedMessages()).hasSize(10)
                .allSatisfy(m -> assertThat(m.getContent()).isInstanceOf(String.class));
    }

    @Test
    void rejectsUnsupportedDocumentType() {
        seedService.seed(5, "mailpit.test", true);

        assertThatThrownBy(() -> jobService.launch(new JobLaunchRequest(null, null, 1, null, null, "XLSX")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private static BodyPart attachmentOf(MimeMessage message) throws Exception {
        MimeMultipart multipart = (MimeMultipart) message.getContent();
        for (int i = 0; i < multipart.getCount(); i++) {
            BodyPart part = multipart.getBodyPart(i);
            if (Part.ATTACHMENT.equalsIgnoreCase(part.getDisposition())) {
                return part;
            }
        }
        throw new AssertionError("El correo no trae adjunto");
    }

    private JobStatusResponse awaitEnd(JobStatusResponse launched) throws InterruptedException {
        Instant deadline = Instant.now().plus(Duration.ofSeconds(60));
        JobStatusResponse status = launched;
        while (Instant.now().isBefore(deadline)) {
            status = jobService.status(launched.executionId());
            if (!Set.of("STARTING", "STARTED", "STOPPING").contains(status.status())) {
                return status;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("El job no termino a tiempo: " + status);
    }

    private Set<String> recipients() throws Exception {
        MimeMessage[] messages = greenMail.getReceivedMessages();
        return Arrays.stream(messages).map(m -> {
            try {
                return m.getAllRecipients()[0].toString();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }).collect(Collectors.toSet());
    }

    private static int freePort() {
        try (ServerSocket socket = new ServerSocket(0)) {
            return socket.getLocalPort();
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
    }
}
