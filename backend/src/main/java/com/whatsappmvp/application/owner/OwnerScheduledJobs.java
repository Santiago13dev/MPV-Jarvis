package com.whatsappmvp.application.owner;

import com.whatsappmvp.application.reservation.ReservationNotificationService;
import com.whatsappmvp.domain.enums.ConversationStatus;
import com.whatsappmvp.domain.enums.ReservationStatus;
import com.whatsappmvp.infrastructure.persistence.entity.ReservationEntity;
import com.whatsappmvp.infrastructure.persistence.jpa.ConversationJpaRepository;
import com.whatsappmvp.infrastructure.persistence.jpa.ReservationJpaRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;

/**
 * Tareas automáticas pensadas para que el dueño no dependa del panel:
 * <ul>
 *   <li>Recordatorio al cliente el día anterior a su reserva (baja los que no llegan).</li>
 *   <li>Resumen de la mañana al dueño por WhatsApp: reservas del día y pendientes.</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OwnerScheduledJobs {

    private final ReservationJpaRepository reservationRepository;
    private final ConversationJpaRepository conversationRepository;
    private final ReservationNotificationService notifications;
    private final OwnerDigestService digest;
    private final OwnerRelayService ownerRelay;
    private final ReviewService reviewService;
    private final Clock clock;

    @Value("${app.reviews.enabled:true}")
    private boolean reviewsEnabled;

    @Value("${app.reminders.enabled:true}")
    private boolean remindersEnabled;

    /** Desde qué hora del día anterior se mandan los recordatorios (no antes, para no escribir de madrugada). */
    @Value("${app.reminders.from-hour:10}")
    private int reminderFromHour;

    @Value("${app.reminders.until-hour:20}")
    private int reminderUntilHour;

    /**
     * Cada 15 minutos: si es buena hora, recuerda las reservas de mañana que aún no se han recordado.
     * Revisar seguido (en vez de una sola vez al día) hace que un reinicio del servidor no se coma los recordatorios.
     */
    @Scheduled(fixedDelayString = "${app.reminders.check-interval-ms:900000}", initialDelay = 120_000)
    public void remindTomorrow() {
        if (!remindersEnabled) return;
        LocalTime now = LocalTime.now(clock);
        if (now.getHour() < reminderFromHour || now.getHour() >= reminderUntilHour) return;
        sendRemindersFor(LocalDate.now(clock).plusDays(1));
    }

    /** Envía el recordatorio a cada reserva activa de ese día que no lo haya recibido. Devuelve cuántos salieron. */
    public int sendRemindersFor(LocalDate date) {
        List<ReservationEntity> list;
        try {
            list = reservationRepository.findByDateAndStatuses(date, ReservationStatus.ACTIVE);
        } catch (Exception e) {
            log.error("[Reminders] No se pudieron consultar las reservas del {}: {}", date, e.getMessage());
            return 0;
        }
        int sent = 0;
        for (ReservationEntity r : list) {
            if (r.getReminderSentAt() != null) continue;
            try {
                // Se marca ANTES de enviar: si el envío falla no se reintenta en bucle cada 15 minutos
                r.setReminderSentAt(LocalDateTime.now(clock));
                reservationRepository.save(r);
                if (notifications.remindCustomer(r)) sent++;
            } catch (Exception e) {
                log.error("[Reminders] Recordatorio fallido reserva #{}: {}", r.getReservationNumber(), e.getMessage());
            }
        }
        if (sent > 0) log.info("[Reminders] {} recordatorio(s) enviados para el {}", sent, date);
        return sent;
    }

    /**
     * Encuesta de reseña a quienes tuvieron reserva confirmada ayer, entre las 11:00 y las 19:00.
     * Cada 15 minutos: los chats que estaban ocupados se intentan en la siguiente pasada.
     */
    @Scheduled(fixedDelayString = "${app.reviews.check-interval-ms:900000}", initialDelay = 180_000)
    public void askYesterdaysReviews() {
        if (!reviewsEnabled) return;
        LocalTime now = LocalTime.now(clock);
        if (now.getHour() < 11 || now.getHour() >= 19) return;
        reviewService.requestReviewsFor(LocalDate.now(clock).minusDays(1));
    }

    /** Lunes temprano: resumen de la semana anterior (lunes a domingo) al dueño. */
    @Scheduled(cron = "${app.owner.weekly-report-cron:0 5 8 * * MON}", zone = "${app.reservations.timezone:America/Bogota}")
    public void weeklyReport() {
        try {
            LocalDate lastMonday = LocalDate.now(clock).minusWeeks(1)
                    .with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY));
            ownerRelay.sendToOwner(digest.weeklyReport(lastMonday, lastMonday.plusDays(6)));
        } catch (Exception e) {
            log.error("[Owner] Reporte semanal fallido: {}", e.getMessage());
        }
    }

    /** Resumen de la mañana al dueño. Solo si hay algo que contar: reservas hoy o clientes esperándolo. */
    @Scheduled(cron = "${app.owner.morning-summary-cron:0 30 7 * * *}", zone = "${app.reservations.timezone:America/Bogota}")
    public void morningSummary() {
        try {
            LocalDate today = LocalDate.now(clock);
            long reservations = reservationRepository.countByDate(today, ReservationStatus.ACTIVE);
            long waiting = conversationRepository.countByStatus(ConversationStatus.HUMAN_TAKEOVER);
            if (reservations == 0 && waiting == 0) return;
            ownerRelay.sendToOwner("☀️ ¡Buenos días!\n\n" + digest.dayReport(today, "Reservas de hoy"));
        } catch (Exception e) {
            log.error("[Owner] Resumen de la mañana fallido: {}", e.getMessage());
        }
    }
}
