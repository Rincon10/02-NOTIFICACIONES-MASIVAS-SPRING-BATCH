package com.escuelaing.edu.co.distribuited_systems.batch_service.document;

import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Genera el documento que se adjunta a la notificacion.
 * <p>
 * Es la misma logica que {@code ContentGeneratorImpl} del generator-service de DOCUMENT-NOTIFICATION-SYSTEM
 * (PDF 1.4 de una pagina escrito a mano, sin librerias, o una pagina HTML), para que las dos arquitecturas
 * hagan el mismo trabajo por notificacion en el benchmark. La diferencia es de diseno, no de carga: alla la
 * generacion es un microservicio aparte comunicado por Kafka; aqui ocurre en el processor de cada chunk.
 *
 * @author Ivan Camilo Rincon Saavedra
 * @version 1.0
 */
@Component
public class DocumentGenerator {

    private static final DateTimeFormatter FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /**
     * @param type       tipo de documento
     * @param customerId identificador del cliente (en esta arquitectura, el correo del destinatario)
     * @param requestId  identificador de la peticion, queda impreso en el documento
     */
    public GeneratedDocument generate(DocumentType type, String customerId, String requestId) {
        String documentId = UUID.randomUUID().toString();
        byte[] content = switch (type) {
            case PDF -> buildPdfBytes(documentId, customerId, requestId);
            case HTML -> buildHtml(documentId, customerId, requestId).getBytes(StandardCharsets.UTF_8);
        };
        // Mismo formato de nombre que document-service: document-<id>.<tipo>
        String fileName = "document-" + documentId + "." + type.name().toLowerCase();
        return new GeneratedDocument(documentId, fileName, type.getMimeType(), content);
    }

    private byte[] buildPdfBytes(String documentId, String customerId, String requestId) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        List<Integer> offsets = new ArrayList<>();

        write(out, "%PDF-1.4\n%âãÏÓ\n");

        offsets.add(out.size());
        write(out, "1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");

        offsets.add(out.size());
        write(out, "2 0 obj\n<< /Type /Pages /Kids [3 0 R] /Count 1 >>\nendobj\n");

        offsets.add(out.size());
        write(out, "3 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 612 792] /Contents 5 0 R "
                + "/Resources << /Font << /F1 4 0 R >> >> >>\nendobj\n");

        offsets.add(out.size());
        write(out, "4 0 obj\n<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>\nendobj\n");

        byte[] streamBytes = buildPageStream(documentId, customerId, requestId);
        offsets.add(out.size());
        write(out, "5 0 obj\n<< /Length " + streamBytes.length + " >>\nstream\n");
        out.writeBytes(streamBytes);
        write(out, "\nendstream\nendobj\n");

        int xrefOffset = out.size();
        write(out, "xref\n");
        write(out, "0 " + (offsets.size() + 1) + "\n");
        write(out, "0000000000 65535 f \n");
        for (int offset : offsets) {
            write(out, String.format("%010d 00000 n \n", offset));
        }
        write(out, "trailer\n<< /Size " + (offsets.size() + 1) + " /Root 1 0 R >>\n");
        write(out, "startxref\n" + xrefOffset + "\n%%EOF\n");
        return out.toByteArray();
    }

    private byte[] buildPageStream(String documentId, String customerId, String requestId) {
        StringBuilder stream = new StringBuilder();
        int y = 740;
        stream.append("BT\n");
        stream.append("/F1 18 Tf\n");
        stream.append("50 ").append(y).append(" Td\n");
        stream.append("(Document Generated) Tj\n");
        y -= 40;
        stream.append("/F1 10 Tf\n");
        stream.append("50 ").append(y).append(" Td\n");
        stream.append("(========================================) Tj\n");
        y -= 25;
        stream.append("/F1 11 Tf\n");
        y = appendPdfLine(stream, "Document ID: " + documentId, y);
        y = appendPdfLine(stream, "Customer ID: " + customerId, y);
        y = appendPdfLine(stream, "Generated At: " + LocalDateTime.now().format(FORMATTER), y);
        y -= 15;
        y = appendPdfLine(stream, "--- Additional Data ---", y);
        y -= 5;
        appendPdfLine(stream, "Request ID: " + requestId, y);
        stream.append("ET\n");
        return stream.toString().getBytes(StandardCharsets.US_ASCII);
    }

    private int appendPdfLine(StringBuilder stream, String text, int y) {
        stream.append("50 ").append(y).append(" Td\n");
        stream.append("(").append(escapePdfString(text)).append(") Tj\n");
        return y - 20;
    }

    private String escapePdfString(String text) {
        return text.replace("\\", "\\\\").replace("(", "\\(").replace(")", "\\)");
    }

    private String buildHtml(String documentId, String customerId, String requestId) {
        return "<!DOCTYPE html>\n<html lang=\"en\">\n<head>\n"
                + "    <meta charset=\"UTF-8\">\n"
                + "    <meta name=\"viewport\" content=\"width=device-width, initial-scale=1.0\">\n"
                + "    <title>Document " + documentId + "</title>\n"
                + "    <style>\n"
                + "        body { font-family: Arial, sans-serif; margin: 40px; }\n"
                + "        .header { background-color: #f0f0f0; padding: 20px; }\n"
                + "        .content { margin-top: 20px; }\n"
                + "        .data-table { border-collapse: collapse; width: 100%; margin-top: 20px; }\n"
                + "        .data-table td { border: 1px solid #ddd; padding: 8px; }\n"
                + "    </style>\n</head>\n<body>\n"
                + "    <div class=\"header\">\n        <h1>Document Generated</h1>\n    </div>\n"
                + "    <div class=\"content\">\n        <h2>Document Information</h2>\n"
                + "        <table class=\"data-table\">\n"
                + row("Document ID", documentId)
                + row("Customer ID", customerId)
                + row("Generated At", LocalDateTime.now().format(FORMATTER))
                + row("Request ID", requestId)
                + "        </table>\n    </div>\n</body>\n</html>";
    }

    private String row(String label, String value) {
        return "            <tr><td><strong>" + label + ":</strong></td><td>" + value + "</td></tr>\n";
    }

    private void write(ByteArrayOutputStream out, String text) {
        out.writeBytes(text.getBytes(StandardCharsets.US_ASCII));
    }
}
