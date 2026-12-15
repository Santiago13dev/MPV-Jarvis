package com.whatsappmvp.infrastructure.persistence.entity;

import com.whatsappmvp.domain.enums.CelebrationType;
import com.whatsappmvp.domain.enums.ReservationType;
import jakarta.persistence.*;
import lombok.*;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.UUID;

/**
 * Borrador de reserva: estado conversacional persistente (uno por conversación).
 * mode CREATE → datos de una reserva nueva.
 * mode MODIFY → los campos son los NUEVOS valores (null = sin cambio) de targetReservationId.
 * mode CANCEL → targetReservationId es la reserva a cancelar.
 */
@Entity
@Table(name = "reservation_drafts")
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ReservationDraftEntity {

    public enum Mode { CREATE, MODIFY, CANCEL }

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "conversation_id", nullable = false, unique = true)
    private UUID conversationId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    @Builder.Default
    private Mode mode = Mode.CREATE;

    /** Qué dato le pidió el bot al cliente en el último turno (DATE, TIME, PARTY_SIZE, NAME, CONFIRM, ...). */
    @Column(length = 30)
    private String awaiting;

    @Enumerated(EnumType.STRING)
    @Column(name = "reservation_type", length = 10)
    private ReservationType reservationType;

    @Column(name = "party_size")
    private Integer partySize;

    @Column(name = "slot_date")
    private LocalDate slotDate;

    @Column(name = "slot_time")
    private LocalTime slotTime;

    @Column(name = "customer_name")
    private String customerName;

    @Enumerated(EnumType.STRING)
    @Column(name = "celebration_type", length = 30)
    private CelebrationType celebrationType;

    @Column
    private Integer honorees;

    @Column(name = "receipt_phone", length = 50)
    private String receiptPhone;

    /**
     * Respuestas seguidas que no se entendieron en la encuesta de celebración.
     * A la segunda se asume "solo guardar el espacio" para no dejar al cliente atrapado.
     */
    @Column(name = "survey_attempts", nullable = false)
    @Builder.Default
    private Integer surveyAttempts = 0;

    /** Veces que pidió una hora fuera del horario de reservas (V36). A la segunda se pasa al dueño. */
    @Column(name = "off_hours_attempts", nullable = false)
    @Builder.Default
    private Integer offHoursAttempts = 0;

    @Column(name = "target_reservation_id")
    private UUID targetReservationId;

    /** Tipo de persona: null (sin preguntar), "NATURAL" o "POLICIA" (miembro de la Policía Nacional). Se pregunta al empezar el flujo. */
    @Column(name = "person_type", length = 10)
    private String personType;

    /** Horas ofrecidas en el último mensaje, CSV "12:00,13:00" (para resolver "la primera"). */
    @Column(name = "offered_times", length = 255)
    private String offeredTimes;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at", nullable = false)
    private LocalDateTime updatedAt;
}
