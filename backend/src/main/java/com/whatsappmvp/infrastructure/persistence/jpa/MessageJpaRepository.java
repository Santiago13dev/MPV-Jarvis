package com.whatsappmvp.infrastructure.persistence.jpa;

import com.whatsappmvp.infrastructure.persistence.entity.MessageEntity;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface MessageJpaRepository extends JpaRepository<MessageEntity, UUID> {

    @Query("SELECT m FROM MessageEntity m JOIN FETCH m.conversation WHERE m.conversation.id = :conversationId ORDER BY m.sentAt ASC")
    Page<MessageEntity> findByConversationIdOrderBySentAtAsc(@Param("conversationId") UUID conversationId, Pageable pageable);

    Optional<MessageEntity> findByWaMessageId(String waMessageId);

    boolean existsByWaMessageId(String waMessageId);

    /**
     * Mensajes de clientes que terminaron respondidos por la IA (ninguna FAQ ni regla los cubrió):
     * material para agregar preguntas frecuentes. Más recientes primero.
     */
    @Query(value = "SELECT i.content FROM messages i " +
            "WHERE i.direction = 'INBOUND' AND i.sent_at >= :from AND i.sent_at < :to " +
            "AND i.content IS NOT NULL AND length(i.content) BETWEEN 6 AND 200 " +
            "AND (SELECT o.processed_by FROM messages o WHERE o.conversation_id = i.conversation_id " +
            "     AND o.direction = 'OUTBOUND' AND o.sent_at >= i.sent_at ORDER BY o.sent_at LIMIT 1) = 'AI' " +
            "ORDER BY i.sent_at DESC LIMIT 60", nativeQuery = true)
    java.util.List<String> findQuestionsAnsweredByAi(@Param("from") java.time.LocalDateTime from,
                                                     @Param("to") java.time.LocalDateTime to);

    /** Último mensaje de cada conversación (vista previa de la lista de chats): [conversation_id, content, direction, processed_by]. */
    @Query(value = "SELECT DISTINCT ON (m.conversation_id) CAST(m.conversation_id AS varchar), m.content, m.direction, m.processed_by " +
            "FROM messages m WHERE m.conversation_id IN (:ids) ORDER BY m.conversation_id, m.sent_at DESC", nativeQuery = true)
    java.util.List<Object[]> findLatestByConversationIds(@Param("ids") java.util.Collection<UUID> ids);

    @Query("SELECT COUNT(m) FROM MessageEntity m WHERE m.direction = 'INBOUND' AND m.sentAt >= :from AND m.sentAt < :to")
    long countInboundBetween(@Param("from") java.time.LocalDateTime from, @Param("to") java.time.LocalDateTime to);

    /** Últimos mensajes de un chat (más reciente primero): contexto para el aviso al dueño. */
    @Query("SELECT m FROM MessageEntity m WHERE m.conversation.id = :conversationId ORDER BY m.sentAt DESC")
    java.util.List<MessageEntity> findRecent(@Param("conversationId") UUID conversationId, Pageable pageable);

    @Query("SELECT COUNT(m) FROM MessageEntity m WHERE m.conversation.contact.id = :contactId")
    long countByContactId(@Param("contactId") UUID contactId);

    @Query("SELECT COUNT(m) FROM MessageEntity m WHERE DATE(m.sentAt) = :date AND m.direction = 'INBOUND'")
    long countInboundByDate(@Param("date") LocalDate date);

    @Query("SELECT COUNT(m) FROM MessageEntity m WHERE DATE(m.sentAt) = :date AND m.direction = 'OUTBOUND'")
    long countOutboundByDate(@Param("date") LocalDate date);

    @Query("SELECT COALESCE(SUM(m.aiTokensUsed), 0) FROM MessageEntity m WHERE DATE(m.sentAt) = :date")
    long sumAiTokensByDate(@Param("date") LocalDate date);

    @Query("SELECT COUNT(m) FROM MessageEntity m WHERE DATE(m.sentAt) = :date AND m.processedBy = 'AI' AND m.direction = 'OUTBOUND'")
    long countAiCallsByDate(@Param("date") LocalDate date);

    @Query("SELECT COUNT(m) FROM MessageEntity m WHERE DATE(m.sentAt) = :date AND m.processedBy = 'FAQ' AND m.direction = 'OUTBOUND'")
    long countFaqByDate(@Param("date") LocalDate date);

    @Query("SELECT COUNT(m) FROM MessageEntity m WHERE DATE(m.sentAt) = :date AND m.processedBy = 'KEYWORD' AND m.direction = 'OUTBOUND'")
    long countKeywordByDate(@Param("date") LocalDate date);

    @Query("SELECT COUNT(m) FROM MessageEntity m WHERE DATE(m.sentAt) = :date AND m.processedBy = 'HUMAN' AND m.direction = 'OUTBOUND'")
    long countHumanByDate(@Param("date") LocalDate date);
}
