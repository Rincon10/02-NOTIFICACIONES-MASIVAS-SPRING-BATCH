package com.escuelaing.edu.co.distribuited_systems.batch_service.document;

import java.util.Locale;
import java.util.Optional;

/**
 * Tipos de documento que se pueden adjuntar (los mismos que genera DOCUMENT-NOTIFICATION-SYSTEM).
 */
public enum DocumentType {
    PDF("application/pdf"),
    HTML("text/html");

    private final String mimeType;

    DocumentType(String mimeType) {
        this.mimeType = mimeType;
    }

    public String getMimeType() {
        return mimeType;
    }

    /** Vacio si el valor no corresponde a un tipo soportado. */
    public static Optional<DocumentType> parse(String value) {
        try {
            return Optional.of(valueOf(value.trim().toUpperCase(Locale.ROOT)));
        } catch (IllegalArgumentException | NullPointerException e) {
            return Optional.empty();
        }
    }
}
