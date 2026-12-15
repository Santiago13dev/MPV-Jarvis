package com.whatsappmvp.application.owner;

import com.whatsappmvp.application.reservation.ReservationMessages;
import com.whatsappmvp.domain.enums.CelebrationType;
import com.whatsappmvp.domain.enums.ConversationStatus;
import com.whatsappmvp.domain.enums.ReservationStatus;
import com.whatsappmvp.domain.enums.ReservationType;
import com.whatsappmvp.infrastructure.persistence.entity.ReservationEntity;
import com.whatsappmvp.infrastructure.persistence.jpa.ConversationJpaRepository;
import com.whatsappmvp.infrastructure.persistence.jpa.ReservationJpaRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * Textos de resumen para el dueño por WhatsApp: reservas de un día (#hoy / #mañana y el resumen de la
 * mañana) y copia de cada reserva nueva. Solo arma textos; quién los envía es OwnerRelayService.
 */
@Service
@RequiredArgsConstructor
public class OwnerDigestService {

    private final ReservationJpaRepository reservationRepository;
    private final ConversationJpaRepository conversationRepository;
    private final ReservationMessages messages;

    /** Reservas activas del día, por hora, con totales y lo que el dueño tiene pendiente. */
    @Transactional(readOnly = true)
    public String dayReport(LocalDate date, String title) {
        List<ReservationEntity> list = reservationRepository.findByDateAndStatuses(date, ReservationStatus.ACTIVE);
        StringBuilder sb = new StringBuilder("📅 *").append(title).append("* — ")
                .append(messages.dateCap(date)).append("\n\n");

        if (list.isEmpty()) {
            sb.append("No hay reservas para este día.");
        } else {
            int people = 0;
            int vip = 0;
            int celebrations = 0;
            for (ReservationEntity r : list) {
                people += r.getPartySize() != null ? r.getPartySize() : 0;
                if (r.getReservationType() == ReservationType.VIP) vip++;
                if (r.getCelebrationType() != null && r.getCelebrationType() != CelebrationType.NONE) celebrations++;
                sb.append(reservationLine(r)).append("\n");
            }
            sb.append("\n👥 *").append(list.size()).append(list.size() == 1 ? " reserva" : " reservas")
                    .append("*, ").append(people).append(" personas");
            if (vip > 0) sb.append(" · ").append(vip).append(" VIP");
            if (celebrations > 0) sb.append(" · ").append(celebrations).append(celebrations == 1 ? " celebración" : " celebraciones");
            sb.append("\n");

            long toReview = list.stream().filter(r -> r.getStatus() == ReservationStatus.PAYMENT_RECEIPT_SENT).count();
            long unpaid = list.stream().filter(r -> r.getStatus() == ReservationStatus.PAYMENT_PENDING
                    || r.getStatus() == ReservationStatus.PENDING).count();
            if (toReview > 0) sb.append("🧾 ").append(toReview).append(" comprobante(s) por revisar\n");
            if (unpaid > 0) sb.append("⏳ ").append(unpaid).append(" sin pagar todavía\n");
        }

        long open = conversationRepository.countByStatus(ConversationStatus.HUMAN_TAKEOVER);
        if (open > 0) {
            sb.append("\n🙋 ").append(open).append(open == 1 ? " cliente espera" : " clientes esperan")
                    .append(" respuesta tuya. Escribe *#chats* para verlos.");
        }
        return sb.toString().trim();
    }

    /** "12:00 PM · Juan Pérez · 5 pers. · 🎂 · confirmada (#104)". */
    public String reservationLine(ReservationEntity r) {
        StringBuilder sb = new StringBuilder("• ");
        sb.append(r.getSlotTime() != null ? messages.time(r.getSlotTime()) : "Sin hora").append(" · ")
                .append(r.getCustomerName() != null ? r.getCustomerName() : "Sin nombre").append(" · ")
                .append(r.getPartySize() != null ? r.getPartySize() : "?").append(" pers.");
        if (r.getReservationType() == ReservationType.VIP) sb.append(" · ⭐VIP");
        if (r.getCelebrationType() != null && r.getCelebrationType() != CelebrationType.NONE) {
            sb.append(" · 🎉 ").append(messages.celebrationLabel(r.getCelebrationType()));
        }
        sb.append(" · ").append(statusShort(r.getStatus()));
        sb.append(" (#").append(r.getReservationNumber()).append(")");
        return sb.toString();
    }

    /** Copia de una reserva recién creada, para el dueño. */
    public String newReservationCopy(ReservationEntity r) {
        StringBuilder sb = new StringBuilder("📌 *Nueva reserva #").append(r.getReservationNumber()).append("*\n\n")
                .append("👤 ").append(r.getCustomerName() != null ? r.getCustomerName() : "Sin nombre")
                .append(" · ").append(OwnerText.prettyPhone(r.getPhoneNumber())).append("\n")
                .append("📅 ").append(messages.dateCap(r.getSlotDate()));
        if (r.getSlotTime() != null) sb.append(" ").append(messages.atTime(r.getSlotTime()));
        sb.append("\n👥 ").append(r.getPartySize()).append(" personas · ")
                .append(messages.typeLabel(r.getReservationType())).append("\n");
        if (r.getCelebrationType() != null && r.getCelebrationType() != CelebrationType.NONE) {
            sb.append("🎉 ").append(messages.celebrationLabel(r.getCelebrationType()));
            if (r.getHonorees() != null && r.getHonorees() > 1) sb.append(" (").append(r.getHonorees()).append(" homenajeados)");
            sb.append("\n");
        }
        BigDecimal total = r.getTotalPrice();
        sb.append("💰 ").append(total != null && total.signum() > 0 ? messages.money(total) : "Sin costo")
                .append(" · ").append(messages.statusLabel(r.getStatus()));
        return sb.toString();
    }

    private String statusShort(ReservationStatus s) {
        return switch (s) {
            case CONFIRMED -> "✅ confirmada";
            case PAYMENT_RECEIPT_SENT -> "🧾 revisar pago";
            case PAYMENT_PENDING, PENDING -> "⏳ sin pagar";
            case CANCELLED -> "cancelada";
            case EXPIRED -> "vencida";
        };
    }
}
