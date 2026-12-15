package com.whatsappmvp.adapter.dto.request;

import lombok.Data;

@Data
public class WebhookMessageRequest {
    private String waMessageId;
    private String phone;
    private String remoteJid;
    private String displayName;

    /** Número real del remitente cuando WhatsApp lo oculta (JID @lid). Sirve para reconocer al dueño. */
    private String senderPhone;

    /** Texto del mensaje que el remitente está respondiendo (deslizar → responder). */
    private String quotedText;
    private String content;
    private String messageType;
    private String timestamp;

    /** Adjunto (imagen/PDF) en base64, solo cuando el cliente envía un posible comprobante de pago. */
    private String mediaBase64;
    private String mediaMimeType;
}
