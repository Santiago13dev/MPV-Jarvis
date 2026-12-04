package com.whatsappmvp.infrastructure.client;

/** El servicio de WhatsApp no está conectado o no responde: el envío puede reintentarse sin duplicar. */
public class WhatsAppUnavailableException extends RuntimeException {

    public WhatsAppUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}
