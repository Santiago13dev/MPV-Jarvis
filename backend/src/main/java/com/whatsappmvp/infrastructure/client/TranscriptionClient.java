package com.whatsappmvp.infrastructure.client;

import com.whatsappmvp.config.AppProperties;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.MultipartBodyBuilder;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;

/**
 * Notas de voz → texto con Whisper en Groq (endpoint compatible con OpenAI: POST /audio/transcriptions).
 * Usa la misma llave y URL que la IA del bot (GROQ_API_KEY / AI_BASE_URL).
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class TranscriptionClient {

    private final AppProperties props;

    @Value("${app.transcription.enabled:true}")
    private boolean enabled;

    @Value("${app.transcription.model:whisper-large-v3-turbo}")
    private String model;

    /** Contexto para que Whisper escriba bien los nombres propios del negocio. */
    private static final String PROMPT =
            "Cliente escribiendo al restaurante La Montaña del Bendito Chicharrón en Sibaté, Colombia: "
                    + "reservas, chicharrón, VIP, cumpleaños, decoración, Nequi, Daviplata, Llave.";

    public boolean isAvailable() {
        String key = props.getOpenai().getApiKey();
        return enabled && key != null && !key.isBlank();
    }

    /** Texto de la nota de voz, o vacío si no se pudo (sin llave, error de red, audio sin voz). */
    public Optional<String> transcribe(byte[] audio, String mimeType) {
        if (!isAvailable() || audio == null || audio.length == 0) return Optional.empty();

        String mime = mimeType != null && !mimeType.isBlank() ? mimeType.split(";")[0].trim() : "audio/ogg";
        String ext = mime.contains("mpeg") || mime.contains("mp3") ? "mp3"
                : mime.contains("mp4") || mime.contains("m4a") || mime.contains("aac") ? "m4a"
                : mime.contains("wav") ? "wav"
                : mime.contains("webm") ? "webm" : "ogg";

        MultipartBodyBuilder body = new MultipartBodyBuilder();
        body.part("file", new ByteArrayResource(audio) {
            @Override
            public String getFilename() {
                return "nota-de-voz." + ext;
            }
        }).contentType(MediaType.parseMediaType(mime));
        body.part("model", model);
        body.part("language", "es");
        body.part("response_format", "json");
        body.part("temperature", "0");
        body.part("prompt", PROMPT);

        try {
            Map<?, ?> response = WebClient.builder()
                    .baseUrl(props.getOpenai().getBaseUrl())
                    .defaultHeader(HttpHeaders.AUTHORIZATION, "Bearer " + props.getOpenai().getApiKey())
                    .build()
                    .post()
                    .uri("/audio/transcriptions")
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .body(BodyInserters.fromMultipartData(body.build()))
                    .retrieve()
                    .bodyToMono(Map.class)
                    .timeout(Duration.ofSeconds(30))
                    .block();
            Object text = response != null ? response.get("text") : null;
            String result = text != null ? text.toString().trim() : "";
            if (result.isBlank()) return Optional.empty();
            log.info("[Transcription] Nota de voz transcrita ({} bytes → {} caracteres)", audio.length, result.length());
            return Optional.of(result);
        } catch (Exception e) {
            log.warn("[Transcription] No se pudo transcribir la nota de voz: {}", e.getMessage());
            return Optional.empty();
        }
    }
}
