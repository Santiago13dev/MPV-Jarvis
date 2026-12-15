package com.whatsappmvp.application.service;

import com.whatsappmvp.domain.enums.ConversationStatus;
import com.whatsappmvp.infrastructure.client.OpenAIServiceClient;
import com.whatsappmvp.infrastructure.client.WhatsAppServiceClient;
import com.whatsappmvp.infrastructure.persistence.entity.BusinessConfigEntity;
import com.whatsappmvp.infrastructure.persistence.entity.ConversationEntity;
import com.whatsappmvp.infrastructure.persistence.jpa.BusinessConfigJpaRepository;
import com.whatsappmvp.infrastructure.persistence.jpa.ConversationJpaRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * Servicio de transferencia a humano — híbrido.
 *
 * 1. Keywords explícitos ("hablar con alguien", "asesor", "queja", etc.)
 * 2. Detección de sentimiento negativo vía AI
 * 3. Timeout — si el bot respondió hace más de humanDelaySeconds y el cliente sigue escribiendo
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class HumanTransferService {

    private final ConversationJpaRepository conversationRepository;
    private final BusinessConfigJpaRepository configRepository;
    private final OpenAIServiceClient openAIClient;
    private final com.whatsappmvp.application.owner.OwnerRelayService ownerRelay;

    /** Pasado este tiempo desde la última respuesta del bot, el mensaje se trata como conversación nueva. */
    static final long TIMEOUT_SESSION_SECONDS = 2 * 60 * 60;

    // Keywords que trigger transferencia inmediata
    // NOTA: "persona" y "humano" se eliminaron porque causan falsos positivos
    // con mensajes como "somos 30 personas". Ya están cubiertos por
    // "hablar con una persona" y "hablar con un humano".
    private static final List<String> TRANSFER_KEYWORDS = List.of(
            "hablar con alguien", "hablar con una persona", "hablar con un humano",
            "hablar con un asesor", "quiero un asesor", "necesito un asesor", "puedo hablar con un asesor",
            "dueño", "encargado", "gerente",
            "queja", "reclamo", "problema grave", "esto es una basura",
            "quiero mi dinero", "reembolso", "estaf", "estafa",
            "hablar con alguien ya", "atención humana"
    );

    /**
     * Verifica si el mensaje contiene keywords de transferencia a humano.
     */
    public boolean hasTransferKeyword(String content) {
        if (content == null || content.isBlank()) return false;
        String normalized = content.trim().toLowerCase();
        // "asesor" solo (lo que el bot le sugiere escribir cuando no sabe algo)
        String bare = normalized.replaceAll("[^a-záéíóúñ ]", "").trim();
        if (List.of("asesor", "un asesor", "asesora", "persona", "una persona", "humano", "agente").contains(bare)) return true;
        return TRANSFER_KEYWORDS.stream().anyMatch(normalized::contains);
    }

    /**
     * Analiza el sentimiento del mensaje usando AI para detectar frustración.
     * Retorna true si el cliente parece molesto/frustrado.
     */
    public boolean isFrustrated(String content, List<Map<String, String>> history) {
        if (content == null || content.isBlank()) return false;

        String sentimentPrompt = """
                Analiza SOLO el último mensaje del usuario y responde ÚNICAMENTE con una palabra:
                - "FRUSTRADO" si el cliente está molesto, enojado, frustrado, usa groserías, amenazas, o expresiones de inconformidad fuerte.
                - "NORMAL" si el mensaje es neutral o positivo.

                Ejemplos de FRUSTRADO: "esto es una mierda", "quiero mi dinero ya", "son unos estafadores", "hablen con el dueño YA", "me tienen harto"
                Ejemplos de NORMAL: "buenos días", "cuánto cuesta?", "quiero hacer una reserva", "gracias"

                Responde SOLO con una palabra: FRUSTRADO o NORMAL.
                """;

        try {
            OpenAIServiceClient.OpenAIResult result = openAIClient.complete(sentimentPrompt, history, content);
            String sentiment = result.getText().trim().toUpperCase();
            boolean frustrated = sentiment.contains("FRUSTRADO");
            if (frustrated) {
                log.info("[HumanTransfer] AI detected frustration: {}", content.substring(0, Math.min(50, content.length())));
            }
            return frustrated;
        } catch (Exception e) {
            log.warn("[HumanTransfer] Sentiment analysis failed: {}", e.getMessage());
            return false;
        }
    }

    /**
     * Verifica si ha pasado el timeout desde la última respuesta del bot.
     * Si el cliente escribe después del timeout, sugiere transferencia.
     */
    public boolean isTimeoutTriggered(ConversationEntity conversation) {
        BusinessConfigEntity config = configRepository.findFirstByOrderByCreatedAtAsc().orElse(null);
        if (config == null || config.getHumanDelaySeconds() == null) return false;

        int delaySeconds = config.getHumanDelaySeconds();
        if (delaySeconds <= 0) return false;

        // Buscar el último mensaje OUTBOUND del bot
        var messages = conversation.getMessages();
        LocalDateTime lastBotMessage = null;
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i).getDirection() == com.whatsappmvp.domain.enums.MessageDirection.OUTBOUND
                && messages.get(i).getProcessedBy() != com.whatsappmvp.domain.enums.ProcessedBy.HUMAN) {
                lastBotMessage = messages.get(i).getSentAt();
                break;
            }
        }

        if (lastBotMessage == null) return false;

        long secondsSinceLastBot = java.time.Duration.between(lastBotMessage, LocalDateTime.now()).getSeconds();
        // Solo dentro de una misma conversación: un cliente que vuelve horas o días después no está
        // "esperando demasiado", es una conversación nueva. Antes se transfería a todo el que regresaba
        // con una pregunta sin FAQ, y ahora cada transferencia le llega al dueño por WhatsApp.
        if (secondsSinceLastBot > delaySeconds && secondsSinceLastBot < TIMEOUT_SESSION_SECONDS) {
            log.info("[HumanTransfer] Timeout triggered: {}s since last bot response (limit: {}s)",
                    secondsSinceLastBot, delaySeconds);
            return true;
        }
        return false;
    }

    /**
     * Ejecuta la transferencia a humano:
     * 1. Cambia estado de conversación a HUMAN_TAKEOVER
     * 2. Notifica al dueño vía WhatsApp
     * 3. Responde al cliente confirmando
     */
    @Transactional
    /**
     * Cambia la conversación a HUMAN_TAKEOVER y notifica al dueño.
     *
     * @return el mensaje que debe enviarse al cliente. El llamador lo envía y persiste
     *         (así queda en el historial del dashboard; antes se enviaba directo y no se guardaba).
     */
    public String transferToHuman(ConversationEntity conversation, String reason, String lastMessage) {
        log.info("[HumanTransfer] Transferring conversation {} to human. Reason: {}",
                conversation.getId(), reason);

        // 1. Cambiar estado
        conversation.setStatus(ConversationStatus.HUMAN_TAKEOVER);
        conversationRepository.save(conversation);

        // 2. Notificar al dueño vía WhatsApp
        notifyOwner(conversation, reason, lastMessage);

        // 3. Mensaje para el cliente (lo envía y persiste MessageProcessingService)
        return switch (reason) {
            case "KEYWORD" -> "Claro, te comunico con un asesor ahora mismo. Un momento por favor. 🙋";
            case "FRUSTRATION" -> "Veo que estás molesto/a. Voy a conectarte con un asesor que te pueda ayudar mejor. Un momento. 🙋";
            case "TIMEOUT" -> "Parece que necesitas más ayuda. Te comunico con un asesor humano. Un momento. 🙋";
            case "AI_OFFER_ACCEPTED" -> "¡Claro! Te comunico con un asesor ahora mismo. Un momento por favor. 🙋";
            case "MIEMBRO_POLICIA" -> "Perfecto, para miembros de la Policía Nacional te atiende directamente un asesor. Un momento por favor. 🙋";
            case "HORARIO_ESPECIAL" -> "Listo, le paso tu solicitud al encargado para que revise si podemos recibirte en ese horario. "
                    + "Te escribe por aquí en un momento. 🙋";
            case "FECHA_ESPECIAL" -> "Listo 🙌 Le paso tu solicitud al encargado para que revise si podemos recibirte "
                    + "ese día. Te escribe por aquí en un momento; cuéntale qué día y a qué hora te gustaría venir.";
            case "EMPLEO" -> "¡Qué bueno que quieras trabajar con nosotros! 🙌 Le paso tu mensaje al encargado y te "
                    + "responde por aquí en cuanto pueda.";
            case "PRECIO_BEBIDAS" -> "¡Claro! 🍹 Los precios de las bebidas te los confirma el encargado: le paso tu "
                    + "pregunta y te responde por aquí en un momento.";
            case "PORCION_PICADA" -> "¡Buena pregunta! 🍖 Le pregunto al encargado para cuántas personas alcanza y "
                    + "te responde por aquí en un momento.";
            case "SIN_RESPUESTA" -> "Buena pregunta 🙌 Esa se la paso al encargado y te responde por aquí en un momento.";
            case "ARCHIVO" -> "📎 Recibí tu archivo. Se lo paso al encargado y te responde por aquí en un momento. 🙋";
            default -> "Un asesor te atenderá muy pronto. Un momento por favor. 🙋";
        };
    }

    /**
     * Avisa al dueño por WhatsApp con número de chat y contexto: él responde ahí mismo y el bot le
     * reenvía la respuesta al cliente (OwnerRelayService). Antes el aviso decía "responde desde el dashboard".
     */
    private void notifyOwner(ConversationEntity conversation, String reason, String lastMessage) {
        try {
            ownerRelay.notifyTransfer(conversation, reasonLabel(reason), lastMessage);
        } catch (Exception e) {
            // El aviso nunca debe impedir la transferencia
            log.error("[HumanTransfer] No se pudo avisar al dueño: {}", e.getMessage());
        }
    }

    static String reasonLabel(String reason) {
        if (reason == null) return "Necesita atención";
        return switch (reason) {
            case "KEYWORD" -> "Pidió hablar con una persona";
            case "FRUSTRATION" -> "Parece molesto o inconforme";
            case "TIMEOUT" -> "Lleva rato escribiendo y el bot no lo resolvió";
            case "AI_OFFER_ACCEPTED" -> "Aceptó hablar con un asesor";
            case "MIEMBRO_POLICIA" -> "Es de la Policía Nacional: reserva especial";
            case "HORARIO_ESPECIAL" -> "Quiere reservar en un horario fuera del establecido";
            case "SIN_RESPUESTA" -> "Hizo una pregunta que el bot no sabe responder";
            case "EMPLEO" -> "Pregunta por trabajo / hoja de vida";
            case "PRECIO_BEBIDAS" -> "Pregunta el precio de las bebidas";
            case "PORCION_PICADA" -> "Pregunta para cuántas personas alcanza la picada";
            case "FECHA_ESPECIAL" -> "Quiere reservar un día en que no se toman reservas";
            case "ARCHIVO" -> "Envió un archivo";
            case "GRUPO_GRANDE" -> "Grupo grande: requiere atención personal";
            case "VIP_OCUPADO" -> "Quería el VIP, pero ya está reservado ese día";
            default -> reason;
        };
    }
}
