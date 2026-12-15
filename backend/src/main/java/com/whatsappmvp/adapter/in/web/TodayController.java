package com.whatsappmvp.adapter.in.web;

import com.whatsappmvp.adapter.dto.response.ApiResponse;
import com.whatsappmvp.adapter.dto.response.ReservationResponse;
import com.whatsappmvp.domain.enums.CelebrationType;
import com.whatsappmvp.domain.enums.ConversationStatus;
import com.whatsappmvp.domain.enums.ReservationStatus;
import com.whatsappmvp.domain.enums.ReservationType;
import com.whatsappmvp.infrastructure.persistence.entity.ConversationEntity;
import com.whatsappmvp.infrastructure.persistence.entity.MessageEntity;
import com.whatsappmvp.infrastructure.persistence.entity.ReservationEntity;
import com.whatsappmvp.infrastructure.persistence.jpa.ConversationJpaRepository;
import com.whatsappmvp.infrastructure.persistence.jpa.MessageJpaRepository;
import com.whatsappmvp.infrastructure.persistence.jpa.ReservationJpaRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

/**
 * Pantalla de inicio del panel ("Hoy"), pensada para el celular del dueño: todo en una sola petición.
 * Reservas de hoy, lo que necesita atención (clientes esperando, comprobantes por revisar) y reseñas.
 */
@RestController
@RequestMapping("/api/today")
@RequiredArgsConstructor
public class TodayController {

    private final ReservationJpaRepository reservationRepository;
    private final ConversationJpaRepository conversationRepository;
    private final MessageJpaRepository messageRepository;
    private final Clock clock;

    public record DayCount(LocalDate date, int reservations, int people) {}

    public record WaitingChat(UUID conversationId, Integer handoffNumber, String name, String phone,
                              String lastMessage, String lastMessageFrom, LocalDateTime lastMessageAt) {}

    public record Review(Long reservationNumber, String customerName, LocalDate date, Short rating, String comment) {}

    public record Today(LocalDate date,
                        List<ReservationResponse> reservations,
                        int people, int vip, int celebrations,
                        DayCount tomorrow,
                        List<ReservationResponse> receiptsToReview,
                        List<WaitingChat> waitingChats,
                        List<Review> recentReviews,
                        Double averageRating, int ratingCount) {}

    @GetMapping
    @Transactional(readOnly = true)
    public ResponseEntity<ApiResponse<Today>> today() {
        LocalDate today = LocalDate.now(clock);

        List<ReservationEntity> todays = reservationRepository.findByDateAndStatuses(today, ReservationStatus.ACTIVE);
        int people = todays.stream().mapToInt(r -> r.getPartySize() != null ? r.getPartySize() : 0).sum();
        int vip = (int) todays.stream().filter(r -> r.getReservationType() == ReservationType.VIP).count();
        int celebrations = (int) todays.stream().filter(r -> r.getCelebrationType() != null
                && r.getCelebrationType() != CelebrationType.NONE).count();

        LocalDate tomorrowDate = today.plusDays(1);
        List<ReservationEntity> tomorrows = reservationRepository.findByDateAndStatuses(tomorrowDate, ReservationStatus.ACTIVE);
        DayCount tomorrow = new DayCount(tomorrowDate, tomorrows.size(),
                tomorrows.stream().mapToInt(r -> r.getPartySize() != null ? r.getPartySize() : 0).sum());

        List<ReservationResponse> receipts = reservationRepository.findReceiptsToReview(today).stream()
                .limit(20).map(ReservationResponse::from).toList();

        List<WaitingChat> waiting = conversationRepository
                .findByStatusOrderByLastMessageAtDesc(ConversationStatus.HUMAN_TAKEOVER, PageRequest.of(0, 20))
                .getContent().stream().map(this::waitingChat).toList();

        List<ReservationEntity> rated = reservationRepository.findRatedSince(today.minusDays(30));
        List<Review> reviews = rated.stream().limit(5)
                .map(r -> new Review(r.getReservationNumber(), r.getCustomerName(), r.getSlotDate(),
                        r.getReviewRating(), r.getReviewComment()))
                .toList();
        Double avg = rated.isEmpty() ? null
                : Math.round(rated.stream().mapToInt(r -> r.getReviewRating()).average().orElse(0) * 10) / 10.0;

        return ResponseEntity.ok(ApiResponse.ok(new Today(today,
                todays.stream().map(ReservationResponse::from).toList(),
                people, vip, celebrations, tomorrow, receipts, waiting, reviews, avg, rated.size())));
    }

    private WaitingChat waitingChat(ConversationEntity c) {
        List<MessageEntity> last = messageRepository.findRecent(c.getId(), PageRequest.of(0, 1));
        MessageEntity m = last.isEmpty() ? null : last.get(0);
        String name = c.getContact().getDisplayName() != null && !c.getContact().getDisplayName().isBlank()
                ? c.getContact().getDisplayName() : c.getContact().getPhone();
        return new WaitingChat(c.getId(), c.getHandoffNumber(), name, c.getContact().getPhone(),
                m != null ? m.getContent() : null,
                m != null ? m.getDirection().name() : null,
                c.getLastMessageAt());
    }
}
