package com.whatsappmvp.infrastructure.persistence.entity;

import com.whatsappmvp.domain.enums.CelebrationType;
import com.whatsappmvp.domain.enums.ReservationStatus;
import com.whatsappmvp.domain.enums.ReservationType;
import jakarta.persistence.*;
import lombok.*;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.UUID;

/**
 * Reserva. La franja (slot_date + slot_time) es la fuente de verdad para disponibilidad;
 * reservation_date se mantiene sincronizada (slot_date + slot_time) por compatibilidad.
 * amount se mantiene igual a total_price por compatibilidad con el dashboard anterior.
 */
@Entity
@Table(name = "reservations")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ReservationEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "reservation_number", nullable = false, updatable = false)
    private Long reservationNumber;

    @Column(name = "customer_name", nullable = false)
    private String customerName;

    @Column(name = "phone_number", nullable = false)
    private String phoneNumber;

    @Column(name = "receipt_phone")
    private String receiptPhone;

    @Enumerated(EnumType.STRING)
    @Column(name = "reservation_type", nullable = false, length = 10)
    @Builder.Default
    private ReservationType reservationType = ReservationType.NORMAL;

    @Column(name = "slot_date", nullable = false)
    private LocalDate slotDate;

    @Column(name = "slot_time", nullable = false)
    private LocalTime slotTime;

    /** Compatibilidad: slot_date + slot_time. */
    @Column(name = "reservation_date", nullable = false)
    private LocalDateTime reservationDate;

    @Column(name = "people_count")
    private Integer partySize;

    @Enumerated(EnumType.STRING)
    @Column(name = "celebration_type", length = 30)
    private CelebrationType celebrationType;

    @Column
    private Integer honorees;

    @Column(name = "unit_price", precision = 12, scale = 2)
    private BigDecimal unitPrice;

    @Column(name = "total_price", precision = 12, scale = 2)
    private BigDecimal totalPrice;

    /** Compatibilidad: igual a total_price. */
    @Column(precision = 12, scale = 2)
    private BigDecimal amount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    @Builder.Default
    private ReservationStatus status = ReservationStatus.PENDING;

    @Column(columnDefinition = "TEXT")
    private String notes;

    @Column(name = "hold_expires_at")
    private LocalDateTime holdExpiresAt;

    @Column(name = "idempotency_key", length = 120)
    private String idempotencyKey;

    @Column(name = "confirmed_at")
    private LocalDateTime confirmedAt;

    @Column(name = "confirmed_by", length = 100)
    private String confirmedBy;

    @Column(name = "cancelled_at")
    private LocalDateTime cancelledAt;

    @Column(name = "cancelled_by", length = 100)
    private String cancelledBy;

    @Column(name = "cancel_reason", columnDefinition = "TEXT")
    private String cancelReason;

    @Column(name = "payment_receipt_uploaded_at")
    private LocalDateTime paymentReceiptUploadedAt;

    /** Cuándo se le envió al cliente el recordatorio del día anterior (V36). */
    @Column(name = "reminder_sent_at")
    private LocalDateTime reminderSentAt;

    /** Reseña después de la visita (V37). */
    @Column(name = "review_requested_at")
    private LocalDateTime reviewRequestedAt;

    /** 1-5 estrellas que dio el cliente. */
    @Column(name = "review_rating")
    private Short reviewRating;

    @Column(name = "review_comment", columnDefinition = "TEXT")
    private String reviewComment;

    /** false = el cliente respondió "No pude ir". null = no se sabe. */
    @Column(name = "attended")
    private Boolean attended;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "conversation_id")
    private ConversationEntity conversation;

    @CreationTimestamp
    @Column(name = "created_at", updatable = false)
    private LocalDateTime createdAt;

    @UpdateTimestamp
    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    /** Mantiene sincronizados los campos de compatibilidad. */
    public void syncLegacyFields() {
        if (slotDate != null && slotTime != null) {
            this.reservationDate = slotDate.atTime(slotTime);
        }
        this.amount = this.totalPrice;
    }
}
