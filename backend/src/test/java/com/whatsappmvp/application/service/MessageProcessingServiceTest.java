package com.whatsappmvp.application.service;

import com.whatsappmvp.application.owner.OwnerRelayService;
import com.whatsappmvp.application.reservation.ReservationConversationService;
import com.whatsappmvp.application.reservation.ReservationConversationService.Kind;
import com.whatsappmvp.application.reservation.ReservationConversationService.Result;
import com.whatsappmvp.config.AppProperties;
import com.whatsappmvp.domain.enums.ConversationStatus;
import com.whatsappmvp.domain.enums.MessageDirection;
import com.whatsappmvp.domain.enums.MessageType;
import com.whatsappmvp.infrastructure.client.WhatsAppServiceClient;
import com.whatsappmvp.infrastructure.persistence.entity.ContactEntity;
import com.whatsappmvp.infrastructure.persistence.entity.ConversationEntity;
import com.whatsappmvp.infrastructure.persistence.entity.MessageEntity;
import com.whatsappmvp.infrastructure.persistence.jpa.BusinessConfigJpaRepository;
import com.whatsappmvp.infrastructure.persistence.jpa.ContactJpaRepository;
import com.whatsappmvp.infrastructure.persistence.jpa.ConversationJpaRepository;
import com.whatsappmvp.infrastructure.persistence.jpa.MessageJpaRepository;
import com.whatsappmvp.infrastructure.websocket.WebSocketEventPublisher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Pipeline de mensajes entrantes sin base de datos ni WhatsApp: los repositorios y clientes son simulados.
 * Cubre las decisiones que más duelen si se rompen: duplicados, bloqueados, asesor humano, spam,
 * transferencia por palabra clave, ubicación y envíos fallidos.
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MessageProcessingServiceTest {

    private static final String PHONE = "573001112233";
    private static final String JID = PHONE + "@s.whatsapp.net";

    @Mock RateLimitService rateLimitService;
    @Mock BusinessHoursService businessHoursService;
    @Mock KeywordMatchingService keywordMatchingService;
    @Mock FaqMatchingService faqMatchingService;
    @Mock AIService aiService;
    @Mock WhatsAppServiceClient whatsAppClient;
    @Mock WebSocketEventPublisher wsPublisher;
    @Mock HumanTransferService humanTransferService;
    @Mock PushNotificationService pushNotificationService;
    @Mock ContactJpaRepository contactRepository;
    @Mock ConversationJpaRepository conversationRepository;
    @Mock MessageJpaRepository messageRepository;
    @Mock BusinessConfigJpaRepository businessConfigRepository;
    @Mock ReservationConversationService reservationConversation;
    @Mock PlatformTransactionManager transactionManager;
    @Mock OwnerRelayService ownerRelay;
    @Mock com.whatsappmvp.infrastructure.client.TranscriptionClient transcriptionClient;
    @Mock com.whatsappmvp.application.owner.ReviewService reviewService;

    private final Map<UUID, MessageEntity> savedMessages = new ConcurrentHashMap<>();
    private MessageProcessingService service;
    private ContactEntity contact;
    private ConversationEntity conversation;

    @BeforeEach
    void setUp() {
        AppProperties props = new AppProperties();
        props.getOutbound().setDelayMinMs(0);   // sin espera "humana" en las pruebas
        props.getOutbound().setDelayMaxMs(0);

        service = new MessageProcessingService(rateLimitService, businessHoursService, keywordMatchingService,
                faqMatchingService, aiService, whatsAppClient, wsPublisher, humanTransferService,
                pushNotificationService, props, contactRepository, conversationRepository, messageRepository,
                businessConfigRepository, reservationConversation, new TransactionTemplate(transactionManager),
                ownerRelay, transcriptionClient, reviewService);

        contact = ContactEntity.builder().id(UUID.randomUUID()).phone(PHONE).displayName("Cliente")
                .lastSeen(LocalDateTime.now()).build();
        conversation = ConversationEntity.builder().id(UUID.randomUUID()).contact(contact)
                .status(ConversationStatus.AUTO).remoteJid(JID).lastMessageAt(LocalDateTime.now()).build();

        when(contactRepository.findByPhone(PHONE)).thenReturn(Optional.of(contact));
        when(contactRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(conversationRepository.findByContactIdAndIsDeletedFalse(contact.getId()))
                .thenReturn(Optional.of(conversation));
        when(conversationRepository.save(any())).thenAnswer(i -> i.getArgument(0));
        when(messageRepository.save(any())).thenAnswer(i -> {
            MessageEntity m = i.getArgument(0);
            if (m.getId() == null) m.setId(UUID.randomUUID());
            savedMessages.put(m.getId(), m);
            return m;
        });
        when(messageRepository.findById(any())).thenAnswer(i -> Optional.ofNullable(savedMessages.get(i.getArgument(0))));
        when(messageRepository.countByContactId(any())).thenReturn(5L);
        when(rateLimitService.isAllowed(PHONE)).thenReturn(true);
        when(reservationConversation.handleText(any(), anyString(), anyString(), any()))
                .thenReturn(new Result(Kind.NOT_HANDLED, null, null));
    }

    private void receive(String text, String waId) {
        service.processIncomingMessage(PHONE, JID, "Cliente", text, waId, MessageType.TEXT);
    }

    private List<MessageEntity> saved(MessageDirection direction) {
        return savedMessages.values().stream().filter(m -> m.getDirection() == direction).toList();
    }

    @Test
    void aDuplicateWhatsAppMessageIsIgnoredCompletely() {
        when(messageRepository.existsByWaMessageId("wamid-dup")).thenReturn(true);

        receive("hola", "wamid-dup");

        verify(contactRepository, never()).findByPhone(anyString());
        verify(messageRepository, never()).save(any());
        verifyNoInteractions(whatsAppClient);
    }

    @Test
    void anEmptyProtocolEventDoesNotCreateContactsNorSpendTheRateLimit() {
        service.processIncomingMessage(PHONE, JID, "Cliente", "  ", "wamid-empty", MessageType.UNKNOWN);

        verify(contactRepository, never()).findByPhone(anyString());
        verify(rateLimitService, never()).isAllowed(anyString());
        verifyNoInteractions(whatsAppClient);
    }

    @Test
    void aBlockedContactGetsNoAnswerAndNothingIsStored() {
        contact.setIsBlocked(true);

        receive("hola", "wamid-blocked");

        verify(messageRepository, never()).save(any());
        verifyNoInteractions(whatsAppClient);
    }

    @Test
    void whenAnAdvisorHasTheChatTheBotStoresTheMessageButStaysQuiet() {
        conversation.setStatus(ConversationStatus.HUMAN_TAKEOVER);

        receive("quiero reservar para 4", "wamid-human");

        assertThat(saved(MessageDirection.INBOUND)).hasSize(1);
        assertThat(saved(MessageDirection.OUTBOUND)).isEmpty();
        verify(wsPublisher).publishConversationUpdate(any());
        verifyNoInteractions(reservationConversation);
        verifyNoInteractions(whatsAppClient);
        // ...pero el dueño recibe el mensaje en su WhatsApp
        verify(ownerRelay).forwardCustomerMessage(conversation, "quiero reservar para 4", MessageType.TEXT);
    }

    @Test
    void aSpammerGetsOneNoticeAndTheMessageIsNotProcessed() {
        when(rateLimitService.isAllowed(PHONE)).thenReturn(false);

        receive("hola", "wamid-spam");

        verify(whatsAppClient).sendText(eq(JID), contains("muchos mensajes"));
        assertThat(saved(MessageDirection.INBOUND)).isEmpty();
        verifyNoInteractions(reservationConversation);
    }

    @Test
    void askingForAnAdvisorTransfersEvenWithABookingInProgress() {
        when(humanTransferService.hasTransferKeyword(anyString())).thenReturn(true);
        when(humanTransferService.transferToHuman(any(), eq("KEYWORD"), anyString()))
                .thenReturn("Te comunico con un asesor.");

        receive("quiero hablar con un asesor", "wamid-advisor");

        verify(reservationConversation).discardDraft(conversation);
        verify(reservationConversation, never()).handleText(any(), anyString(), anyString(), any());
        verify(whatsAppClient).sendText(JID, "Te comunico con un asesor.");
    }

    @Test
    void askingWhereTheRestaurantIsSendsTheTextAndThenTheMapPin() {
        receive("¿dónde están ubicados?", "wamid-location");

        InOrder order = inOrder(whatsAppClient);
        order.verify(whatsAppClient).sendText(eq(JID), contains("BENDITO CHICHARRÓN"));
        order.verify(whatsAppClient).sendLocation(eq(JID), anyDouble(), anyDouble(), anyString());
    }

    @Test
    void aReplyThatCouldNotBeSentIsMarkedAsFailedForTheDashboard() {
        when(reservationConversation.handleText(any(), anyString(), anyString(), any()))
                .thenReturn(new Result(Kind.REPLY, "¿Para qué día te gustaría?", null));
        doThrow(new RuntimeException("servicio caído")).when(whatsAppClient).sendText(anyString(), anyString());

        receive("quiero reservar para 4", "wamid-fail");

        List<MessageEntity> outbound = saved(MessageDirection.OUTBOUND);
        assertThat(outbound).hasSize(1);
        assertThat(outbound.get(0).getStatus()).isEqualTo("FAILED");
        verify(rateLimitService).releaseOutbound(PHONE);   // el cupo de envío se devuelve aunque falle
    }

    @Test
    void aGreetingIsAnsweredWithTheWelcomeAndReachesTheDashboardAndPush() {
        when(businessHoursService.getWelcomeMessage()).thenReturn("¡Bienvenido a Bendito Chicharrón!");

        receive("hola", "wamid-push");

        verify(whatsAppClient).sendText(JID, "¡Bienvenido a Bendito Chicharrón!");

        verify(wsPublisher).publishConversationUpdate(any());
        verify(pushNotificationService).notifyIncomingMessage(eq(conversation), eq("Cliente"), eq(PHONE),
                eq("hola"), eq(MessageType.TEXT), anyBoolean());
    }

    @Test
    void aVoiceNoteIsTranscribedAndHandledLikeAWrittenMessage() {
        when(transcriptionClient.transcribe(any(), anyString()))
                .thenReturn(Optional.of("quiero reservar para 4 el sábado"));
        when(reservationConversation.handleText(any(), anyString(), anyString(), any()))
                .thenReturn(new Result(Kind.REPLY, "¿A qué hora te gustaría?", null));

        service.processIncomingMessage(PHONE, JID, "Cliente", null, "wamid-voice", MessageType.AUDIO,
                java.util.Base64.getEncoder().encodeToString(new byte[]{1, 2, 3}), "audio/ogg; codecs=opus");

        verify(reservationConversation).handleText(any(), eq(PHONE), eq("quiero reservar para 4 el sábado"), any());
        verify(whatsAppClient).sendText(JID, "¿A qué hora te gustaría?");
        // En el panel queda marcado como nota de voz
        assertThat(saved(MessageDirection.INBOUND).get(0).getContent()).isEqualTo("🎤 quiero reservar para 4 el sábado");
    }

    @Test
    void aVoiceNoteThatCouldNotBeUnderstoodAsksTheCustomerToWriteIt() {
        // transcriptionClient devuelve vacío por defecto (sin llave, error, audio sin voz)
        service.processIncomingMessage(PHONE, JID, "Cliente", null, "wamid-voice-2", MessageType.AUDIO,
                java.util.Base64.getEncoder().encodeToString(new byte[]{1, 2, 3}), "audio/ogg");

        verify(whatsAppClient).sendText(eq(JID), contains("nota de voz"));
    }

    @Test
    void whenNeitherTheFaqsNorTheAiKnowTheAnswerTheQuestionGoesStraightToTheOwner() {
        when(aiService.generateResponse(any(), anyString()))
                .thenReturn(new com.whatsappmvp.infrastructure.client.OpenAIServiceClient.OpenAIResult(
                        "[PASAR_AL_ENCARGADO]", 40));
        when(humanTransferService.transferToHuman(any(), eq("SIN_RESPUESTA"), anyString()))
                .thenReturn("Esa se la paso al encargado.");

        receive("¿tienen aguapanela?", "wamid-unknown");

        verify(humanTransferService).transferToHuman(conversation, "SIN_RESPUESTA", "¿tienen aguapanela?");
        verify(whatsAppClient).sendText(JID, "Esa se la paso al encargado.");
        verify(whatsAppClient, never()).sendText(JID, "[PASAR_AL_ENCARGADO]");
    }

    @Test
    void whenTheAiIsDownTheOwnerAnswersInsteadOfAPromiseThatNeverArrives() {
        when(aiService.generateResponse(any(), anyString()))
                .thenReturn(new com.whatsappmvp.infrastructure.client.OpenAIServiceClient.OpenAIResult("", 0, true));
        when(humanTransferService.transferToHuman(any(), eq("SIN_RESPUESTA"), anyString()))
                .thenReturn("Esa se la paso al encargado.");

        receive("¿hacen asados por encargo?", "wamid-ai-down");

        verify(whatsAppClient).sendText(JID, "Esa se la paso al encargado.");
    }

    @Test
    void aThankYouGetsAShortReplyWithoutAiNorOwner() {
        receive("muchas gracias", "wamid-thanks");

        verify(whatsAppClient).sendText(eq(JID), contains("Con gusto"));
        verifyNoInteractions(aiService);
        verify(humanTransferService, never()).transferToHuman(any(), anyString(), anyString());
    }
}
