package com.whatsappmvp.application.reservation;

import com.whatsappmvp.application.reservation.AvailabilityModels.PriceQuote;
import com.whatsappmvp.application.reservation.AvailabilityModels.RequestCheck;
import com.whatsappmvp.domain.enums.CelebrationType;
import com.whatsappmvp.domain.enums.ReservationStatus;
import com.whatsappmvp.domain.enums.ReservationType;
import com.whatsappmvp.infrastructure.persistence.entity.ReservationEntity;
import com.whatsappmvp.infrastructure.persistence.entity.RestaurantSettingsEntity;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * Textos al cliente. TODO dato (fechas, cupos, precios, alternativas) viene del backend:
 * la IA nunca redacta cifras ni disponibilidad. Los textos son humanos, nunca códigos de error.
 */
@Component
@RequiredArgsConstructor
public class ReservationMessages {

    private static final Locale ES = new Locale("es", "CO");
    private static final DateTimeFormatter DATE_FMT = DateTimeFormatter.ofPattern("EEEE d 'de' MMMM", ES);

    private final RestaurantSettingsService settingsService;
    private final Clock clock;

    // ── Formato ───────────────────────────────────────────────────────────

    public String date(LocalDate d) {
        return d.format(DATE_FMT);
    }

    public String dateCap(LocalDate d) {
        String s = date(d);
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

    public String time(LocalTime t) {
        int h = t.getHour() % 12 == 0 ? 12 : t.getHour() % 12;
        return String.format("%d:%02d %s", h, t.getMinute(), t.getHour() < 12 ? "AM" : "PM");
    }

    /** "a la 1:00 PM" / "a las 2:30 PM". */
    public String atTime(LocalTime t) {
        int h = t.getHour() % 12 == 0 ? 12 : t.getHour() % 12;
        return (h == 1 ? "a la " : "a las ") + time(t);
    }

    public String times(List<LocalTime> ts) {
        return join(ts.stream().map(this::time).toList());
    }

    public String money(BigDecimal v) {
        return "$" + String.format(Locale.GERMANY, "%,.0f", v);
    }

    public String typeLabel(ReservationType t) {
        return t == ReservationType.VIP ? "Espacio VIP privado" : "Reserva normal";
    }

    public String statusLabel(ReservationStatus s) {
        return switch (s) {
            case PENDING -> "pendiente";
            case PAYMENT_PENDING -> "pendiente de pago";
            case PAYMENT_RECEIPT_SENT -> "comprobante recibido, en revisión";
            case CONFIRMED -> "confirmada";
            case CANCELLED -> "cancelada";
            case EXPIRED -> "vencida";
        };
    }

    public String operatingDaysText() {
        RestaurantSettingsEntity s = settingsService.get();
        List<String> days = s.operatingDaysSet().stream()
                .sorted()
                .map(this::pluralDay)
                .collect(Collectors.toCollection(ArrayList::new));
        if (Boolean.TRUE.equals(s.getOpenOnHolidayMondays())
                && !s.operatingDaysSet().contains(DayOfWeek.MONDAY)) {
            days.add("lunes festivos");
        }
        return join(days);
    }

    /** Días que aplican a cada tipo: normal solo sábados/festivos; VIP también domingos. */
    public String operatingDaysText(ReservationType type) {
        RestaurantSettingsEntity s = settingsService.get();
        List<String> days = new ArrayList<>();
        if (type == ReservationType.NORMAL) {
            days.add("sábados");
        } else {
            days.add("sábados");
            days.add("domingos");
        }
        if (Boolean.TRUE.equals(s.getOpenOnHolidayMondays())) days.add("lunes festivos");
        return join(days);
    }

    public String celebrationLabel(CelebrationType c) {
        if (c == null || c == CelebrationType.NONE) return "Solo guardar el espacio";
        return switch (c) {
            case BIRTHDAY, BIRTHDAY_MALE -> "Cumpleaños (hombre)";
            case BIRTHDAY_FEMALE -> "Cumpleaños (mujer)";
            case ANNIVERSARY -> "Aniversario";
            case GRADUATION -> "Grado";
            case FIRST_COMMUNION -> "Primera comunión";
            case NONE -> "Solo guardar el espacio";
        };
    }

    private String pluralDay(DayOfWeek d) {
        return switch (d) {
            case MONDAY -> "lunes";
            case TUESDAY -> "martes";
            case WEDNESDAY -> "miércoles";
            case THURSDAY -> "jueves";
            case FRIDAY -> "viernes";
            case SATURDAY -> "sábados";
            case SUNDAY -> "domingos";
        };
    }

    public String join(List<String> items) {
        if (items.isEmpty()) return "";
        if (items.size() == 1) return items.get(0);
        return String.join(", ", items.subList(0, items.size() - 1)) + " y " + items.get(items.size() - 1);
    }

    private String orJoin(List<String> items) {
        if (items.size() <= 1) return join(items);
        return String.join(", ", items.subList(0, items.size() - 1)) + " o " + items.get(items.size() - 1);
    }

    // ── Preguntas por datos faltantes ─────────────────────────────────────

    public String askReservationType() {
        return "¡Claro! Con gusto te ayudo con tu reserva 😊 ¿Qué tipo de reserva quieres?\n\n"
                + "• Reserva normal: " + operatingDaysText(ReservationType.NORMAL) + "\n"
                + "• VIP privado: " + operatingDaysText(ReservationType.VIP) + ", máximo "
                + settingsService.get().getVipCapacity() + " personas";
    }

    /** Primera pregunta del flujo: persona natural o miembro de la Policía Nacional. */
    public String askPersonType() {
        return "Antes de empezar, cuéntame: ¿tu reserva es para una *persona natural* o eres *miembro de la Policía Nacional*?";
    }

    /** Pregunta final: ¿se entendió todo o necesita un asesor? */
    public String askAllClear() {
        return "¿Se entendió todo o necesitas ayuda de un asesor?";
    }

    public String vipPartyTooLarge(int max) {
        return "El espacio VIP privado es para máximo " + max + " personas. "
                + "¿Para cuántas personas sería? Si son más, puedo ofrecerte una reserva normal: escribe *reserva normal*.";
    }

    public String askEverything() {
        return "¡Claro! Con gusto te ayudo con tu reserva 😊 Cuéntame para cuántas personas y para qué día.\n\n"
                + "• Reserva normal: " + operatingDaysText(ReservationType.NORMAL) + "\n"
                + "• Espacio VIP privado: " + operatingDaysText(ReservationType.VIP) + "\n\n"
                + "También te preguntaré el motivo de la celebración (cumpleaños, aniversario, grado o primera comunión) "
                + "y si es solo para guardar el espacio.";
    }

    /** Respuesta a "¿tienen VIP?" / "¿cómo es el espacio privado?". */
    public String vipInfo() {
        RestaurantSettingsEntity s = settingsService.get();
        return "¡Sí! Tenemos un espacio VIP privado 🥂\n\n"
                + "• Capacidad: hasta " + s.getVipCapacity() + " personas\n"
                + "• Valor: " + money(s.getVipPrice()) + " por el espacio completo (no por persona)\n"
                + "• Disponible " + operatingDaysText(ReservationType.VIP) + ", en los horarios de reserva\n"
                + "• No permite mascotas ni personas con movilidad reducida\n\n"
                + "¿Quieres reservarlo? Dime para cuántas personas y qué día te gustaría.";
    }

    public String vipRestrictionOffer() {
        return "Para el espacio VIP no manejamos mascotas ni personas con movilidad reducida. "
                + "¿Quieres que te reserve una mesa normal en sábado o lunes festivo?";
    }

    public String askPartySize() {
        return "Perfecto. ¿Para cuántas personas sería?";
    }

    public String askPartySize(ReservationType type) {
        if (type == ReservationType.VIP) {
            return "Perfecto. ¿Para cuántas personas sería? El espacio VIP es para máximo "
                    + settingsService.get().getVipCapacity() + " personas.";
        }
        return "Perfecto. ¿Para cuántas personas sería?";
    }

    public String askDate(Integer partySize) {
        return askDate(partySize, ReservationType.NORMAL);
    }

    public String askDate(Integer partySize, ReservationType type) {
        return "Claro. ¿Para qué día te gustaría? 📅 Las reservas son *únicamente* los " + operatingDaysText(type) + ".\n\n"
                + "Si quieres venir otro día, elige *" + OTHER_DAY_OPTION + "* y le paso tu solicitud al encargado "
                + "para revisar si es posible.";
    }

    public String askDateAmbiguous(String note) {
        return askDateAmbiguous(note, ReservationType.NORMAL);
    }

    public String askDateAmbiguous(String note, ReservationType type) {
        if (note != null && note.startsWith("WEEKDAY|")) {
            return askWeekdayMismatch(note);
        }
        return "WEEKEND".equals(note)
                ? "¿Prefieres el sábado o el domingo? Reservamos " + operatingDaysText(type) + "."
                : "Me mencionaste varias fechas. ¿Para cuál día quieres la reserva?";
    }

    /** "sábado 30" cuando el 30 cae viernes: se pregunta en vez de elegir por el cliente. */
    public String askWeekdayMismatch(String note) {
        String[] parts = note.split("\\|");
        LocalDate numeric = LocalDate.parse(parts[1]);
        LocalDate weekday = LocalDate.parse(parts[2]);
        return "El " + dayAndMonth(numeric) + " cae " + dayName(numeric) + ", no " + dayName(weekday) + ". "
                + "¿Quieres el " + date(numeric) + " o el " + date(weekday) + "?";
    }

    private String dayAndMonth(LocalDate d) {
        return d.format(DateTimeFormatter.ofPattern("d 'de' MMMM", ES));
    }

    private String dayName(LocalDate d) {
        return d.getDayOfWeek().getDisplayName(TextStyle.FULL, ES);
    }

    public String askCelebration() {
        return "¿Cuál es el motivo de la reserva? 🎉\n\n"
                + "• Cumpleaños (hombre o mujer)\n"
                + "• Aniversario\n"
                + "• Grado\n"
                + "• Primera comunión\n"
                + "• Solo guardar el espacio (sin postre ni decoración)\n\n"
                + "Si es cumpleaños, dime también si es hombre o mujer.";
    }

    /** Segunda oportunidad: se repite la pregunta con una salida explícita. */
    public String askCelebrationRetry() {
        return "No entendí el motivo 🤔 Dime una de estas opciones:\n\n"
                + "• Cumpleaños hombre / Cumpleaños mujer\n"
                + "• Aniversario\n"
                + "• Grado\n"
                + "• Primera comunión\n\n"
                + "Si no vas a celebrar nada, responde *no* y seguimos con tu reserva sin costo.";
    }

    /** Aviso cuando la encuesta se cierra sola para no dejar la conversación atrapada. */
    public String surveySkipped() {
        return "No alcancé a entender el motivo, así que dejo tu reserva sin celebración "
                + "(solo guardar el espacio, sin costo). Si querías celebrar algo, dímelo ahora.";
    }

    public String askBirthdayGender() {
        return "¿El cumpleaños es de hombre o de mujer? 🎂";
    }

    public String askHonorees() {
        return "¿Cuántos homenajeados son? El paquete incluye postre y decoración para 1 persona; "
                + "cada homenajeado adicional suma " + money(settingsService.get().getExtraHonoreePrice()) + ".";
    }

    /** Pregunta explícita por la decoración y el postre (opcional, +$40.000). */
    public String askDecoration() {
        return "¿Quieres decoración y postre? 🎂 El paquete vale "
                + money(settingsService.get().getCelebrationPrice())
                + " e incluye el postre para 1 homenajeado; cada homenajeado adicional suma "
                + money(settingsService.get().getExtraHonoreePrice()) + ".";
    }

    public String askName() {
        return "¿A nombre de quién dejo la reserva?";
    }

    public String askTime(LocalDate date) {
        return "Perfecto. ¿A qué hora del " + date(date) + " te gustaría reservar?";
    }

    /** Opción extra de la encuesta de días: lleva directo al encargado (ver wantsAnotherDay). */
    public static final String OTHER_DAY_OPTION = "Otro día 🙋";

    /** Opción extra de la encuesta de horas: lleva al encargado (ver wantsAnotherTime). */
    public static final String OTHER_TIME_OPTION = "Otro horario 🙋";

    /** Al final de "ese día no atendemos": el cliente puede pedir que el encargado lo revise. */
    private static final String SPECIAL_DAY_HINT = "\n\nSi necesitas sí o sí esa fecha, escribe *encargado* y le paso "
            + "tu solicitud para que revise si es posible. 🙋";

    public String offerSlots(LocalDate date, int partySize, ReservationType type, List<LocalTime> slots) {
        String who = type == ReservationType.VIP ? "el espacio VIP" : "" + partySize + " personas";
        return "Para " + who + " el " + date(date) + " tengo disponibilidad " + orJoin(
                slots.stream().map(t -> atTime(t)).toList()) + ". ¿Cuál prefieres?\n\n"
                + "Si necesitas otra hora, elige *" + OTHER_TIME_OPTION + "* y le paso tu solicitud al encargado "
                + "para revisar si es posible. 🙋";
    }

    public String noSlotsThatDay(LocalDate date, List<LocalDate> nextDays) {
        String base = "Para el " + date(date) + " ya no tengo horarios disponibles con ese tamaño de grupo.";
        return (nextDays.isEmpty() ? base
                : base + " Puedo revisar el " + orJoin(nextDays.stream().map(this::date).toList()) + ". ¿Te sirve?")
                + SPECIAL_DAY_HINT;
    }

    public String noSlotsInPeriod(LocalDate date) {
        return "En ese momento del día no tengo horarios disponibles el " + date(date)
                + ". ¿Quieres que te muestre los demás horarios?";
    }

    // ── Resumen y confirmación ────────────────────────────────────────────

    public String summaryBlock(ReservationType type, LocalDate date, LocalTime time, int partySize,
                               PriceQuote price, String customerName) {
        return summaryBlock(type, date, time, partySize, price, customerName, null, null);
    }

    public String summaryBlock(ReservationType type, LocalDate date, LocalTime time, int partySize,
                               PriceQuote price, String customerName,
                               CelebrationType celebration, Integer honorees) {
        StringBuilder sb = new StringBuilder();
        sb.append("📅 ").append(dateCap(date)).append("\n");
        sb.append("🕐 ").append(time(time)).append("\n");
        sb.append("👥 ").append(partySize).append(partySize == 1 ? " persona" : " personas").append("\n");
        sb.append("🍽️ ").append(typeLabel(type)).append("\n");
        if (celebration != null && celebration.isCelebration()) {
            sb.append("🎉 ").append(celebrationLabel(celebration)).append("\n");
            sb.append("🎁 ").append(honorees != null && honorees > 0 ? honorees : 1)
                    .append(honorees != null && honorees > 1 ? " homenajeados" : " homenajeado").append("\n");
        }
        if (price.totalPrice() == null || price.totalPrice().signum() == 0) {
            sb.append("💰 Sin costo (solo guardar el espacio)");
        } else if (type == ReservationType.VIP && celebration != null && celebration.isCelebration()) {
            sb.append("💰 Total: ").append(money(price.totalPrice()))
              .append(" (espacio VIP + celebración)");
        } else if (type == ReservationType.VIP) {
            sb.append("💰 Total: ").append(money(price.totalPrice())).append(" (valor del espacio completo)");
        } else if (celebration != null && celebration.isCelebration()) {
            sb.append("💰 Total: ").append(money(price.totalPrice()))
              .append(" (incluye postre y decoración)");
        } else if (price.perPerson()) {
            sb.append("💰 Total: ").append(money(price.totalPrice()))
              .append(" (").append(money(price.unitPrice())).append(" por persona)");
        } else {
            sb.append("💰 Total: ").append(money(price.totalPrice())).append(" (valor fijo por reserva)");
        }
        if (customerName != null && !customerName.isBlank()) {
            sb.append("\n👤 A nombre de ").append(customerName);
        }
        return sb.toString();
    }

    public String confirmPrompt(ReservationType type, LocalDate date, LocalTime time, int partySize,
                                PriceQuote price, String customerName) {
        return confirmPrompt(type, date, time, partySize, price, customerName, null, null);
    }

    public String confirmPrompt(ReservationType type, LocalDate date, LocalTime time, int partySize,
                                PriceQuote price, String customerName,
                                CelebrationType celebration, Integer honorees) {
        return "Perfecto. Tengo estos datos:\n\n"
                + summaryBlock(type, date, time, partySize, price, customerName, celebration, honorees)
                + "\n\n¿Deseas continuar? Responde *sí* para reservar o dime qué quieres cambiar.";
    }

    public String created(ReservationEntity r) {
        PriceQuote price = new PriceQuote(r.getReservationType(), r.getPartySize(), r.getUnitPrice(),
                r.getTotalPrice(), false);
        StringBuilder sb = new StringBuilder();
        sb.append("¡Listo! Registré tu reserva con el número *#").append(r.getReservationNumber()).append("* ✅\n\n");
        sb.append(summaryBlock(r.getReservationType(), r.getSlotDate(), r.getSlotTime(),
                r.getPartySize(), price, r.getCustomerName(), r.getCelebrationType(), r.getHonorees()));
        sb.append("\n\n").append(paymentText(r));
        return sb.toString();
    }

    public String paymentText(ReservationEntity r) {
        RestaurantSettingsEntity s = settingsService.get();
        BigDecimal total = r.getTotalPrice() != null ? r.getTotalPrice() : BigDecimal.ZERO;
        StringBuilder sb = new StringBuilder();
        if (total.signum() == 0) {
            sb.append("✅ No tienes que pagar nada: tu reserva es solo para guardar el espacio.\n\n");
            sb.append("⏰ La mesa se guarda 15 minutos después de la hora. Si no llegas, puede quedar disponible.");
            return sb.toString();
        }
        sb.append("💳 *Para confirmarla debes pagar ").append(money(total)).append("*.\n");
        if (s.getPaymentInstructions() != null) {
            sb.append(s.getPaymentInstructions()).append("\n");
        } else {
            sb.append("Un asesor te compartirá los datos para el pago.\n");
        }
        sb.append("Cuando pagues, envíame aquí la captura del comprobante.\n\n");
        sb.append("⚠️ Por favor paga tu reserva: si no se paga, el espacio no quedará reservado, "
                + "se reasignará y tu reserva será cancelada.\n");
        sb.append("⏰ La mesa se guarda 30 minutos después de la hora.");
        return sb.toString();
    }

    private String holdText(LocalDateTime exp) {
        LocalDate today = LocalDate.now(clock);
        String t = time(exp.toLocalTime());
        if (exp.toLocalDate().equals(today)) return "hasta las " + t;
        return "hasta el " + date(exp.toLocalDate()) + " a las " + t;
    }

    // ── Validaciones antes de tener fecha ──────────────────────────────────

    /** Número de personas inválido (0 o negativo) todavía sin fecha. */
    public String partyInvalid() {
        return "Necesito un número de personas válido (mínimo 1). ¿Para cuántas personas sería?";
    }

    /** Grupo mayor al máximo permitido, todavía sin fecha → asesor humano. */
    public String partyTooLarge(int max) {
        return "Para grupos de más de " + max + " personas lo mejor es que te ayude un asesor del restaurante. "
                + "¿Quieres que te comunique con uno?";
    }

    // ── Rechazos del backend → texto humano ───────────────────────────────

    /** Traduce el resultado del backend (motivo + alternativas reales) a una respuesta natural. */
    public String reasonText(RequestCheck c) {
        List<String> altTimes = c.alternatives().stream().map(this::atTime).toList();
        String who = c.type() == ReservationType.VIP ? "el espacio VIP" : c.partySize() + " personas";
        return switch (c.reason()) {
            case OK -> "Todo en orden.";
            case CLOSED_DAY -> {
                if (c.type() == ReservationType.NORMAL && c.date() != null
                        && c.date().getDayOfWeek() == DayOfWeek.SUNDAY) {
                    yield "Los domingos solo tenemos espacio VIP. ¿Quieres que te reserve el VIP o te ofrezco "
                            + operatingDaysText(ReservationType.NORMAL) + "?" + offerDays(c.nextOperatingDays());
                }
                yield "Para el " + date(c.date()) + " no tenemos servicio. Atendemos únicamente "
                        + operatingDaysText(c.type()) + "." + offerDays(c.nextOperatingDays()) + SPECIAL_DAY_HINT;
            }
            case PAST_DATE -> "Esa fecha ya pasó." + offerDays(c.nextOperatingDays());
            case BLOCKED -> {
                String base = "Para el " + date(c.date()) + (c.time() != null ? " " + atTime(c.time()) : "")
                        + " no estamos recibiendo reservas.";
                yield !altTimes.isEmpty()
                        ? base + " Tengo disponibilidad " + orJoin(altTimes) + ". ¿Cuál prefieres?"
                        : base + offerDays(c.nextOperatingDays()) + SPECIAL_DAY_HINT;
            }
            case INVALID_SLOT -> "Tomamos reservas en estos horarios: " + slotListText() + ". ¿Cuál prefieres?";
            case SLOT_PASSED -> !altTimes.isEmpty()
                    ? "Esa hora ya pasó por hoy. Tengo disponibilidad " + orJoin(altTimes) + ". ¿Cuál prefieres?"
                    : "Esa hora ya pasó por hoy y no quedan más horarios disponibles.";
            case INVALID_PARTY_SIZE -> "Necesito un número de personas válido (mínimo 1).";
            case PARTY_TOO_LARGE -> "Para grupos tan grandes lo mejor es que te ayude un asesor del restaurante. "
                    + "¿Quieres que te comunique con uno?";
            case INSUFFICIENT_CAPACITY -> {
                String base = "Para " + atTime(c.time()) + " ya no tenemos suficientes cupos para " + who + ".";
                yield !altTimes.isEmpty()
                        ? "Para " + who + " " + atTime(c.time()) + " ya no tenemos cupo suficiente. Tengo disponibilidad "
                          + orJoin(altTimes) + ". ¿Cuál prefieres?"
                        : base + " Tampoco tengo otros horarios con cupo ese día. ¿Quieres que revise otro día?";
            }
            case VIP_TAKEN -> "El espacio VIP ya está reservado para el " + date(c.date()) + ".";
            case VIP_CAPACITY_EXCEEDED -> "El espacio VIP tiene capacidad para hasta "
                    + settingsService.get().getVipCapacity() + " personas. ¿Prefieres una reserva normal para el grupo?";
        };
    }

    /** El VIP es un único espacio físico: si ya se reservó ese día, se ofrece un asesor. */
    public String vipTakenForDay(LocalDate date) {
        return "El espacio VIP ya está reservado para el " + date(date) + ". "
                + "¿Quieres que te comunique con un asesor para revisar opciones?";
    }

    private String offerDays(List<LocalDate> days) {
        if (days.isEmpty()) return "";
        return " Si quieres, puedo ayudarte a reservar para el " + orJoin(days.stream().map(this::date).toList()) + ".";
    }

    /** Pidió una hora por fuera del horario de reservas. */
    /** El cliente pide "otra hora" sin decir cuál. */
    public String askOtherTime() {
        return "¡Claro! 🙌 ¿A qué hora te gustaría? Las reservas normalmente son a las " + slotListText() + ".\n\n"
                + "Escríbeme la hora que necesitas (por ejemplo *3:00 pm*). Si es por fuera de esos horarios, "
                + "le aviso al encargado para que lo revise contigo.";
    }

    public String offHours(LocalTime asked) {
        return "Las reservas las tomamos en estos horarios: " + slotListText() + ". ¿Te sirve alguno?\n\n"
                + "Si necesitas sí o sí " + (asked.getHour() % 12 == 1 ? "la " : "las ") + time(asked)
                + ", escríbeme de nuevo esa hora y te comunico con el encargado para revisarlo contigo. 🙋";
    }

    private String slotListText() {
        return join(slotTimesOf().stream().map(this::time).toList());
    }

    private List<LocalTime> slotTimesOf() {
        RestaurantSettingsEntity s = settingsService.get();
        List<LocalTime> out = new java.util.ArrayList<>();
        int step = Math.max(5, s.getSlotIntervalMinutes());
        for (int m = s.getReservationStartTime().toSecondOfDay() / 60;
             m <= s.getReservationEndTime().toSecondOfDay() / 60; m += step) {
            out.add(LocalTime.of(m / 60, m % 60));
        }
        return out;
    }

    // ── Consultar / modificar / cancelar ──────────────────────────────────

    public String reservationLine(ReservationEntity r) {
        return "#" + r.getReservationNumber() + " · " + date(r.getSlotDate()) + " " + time(r.getSlotTime())
                + " · " + r.getPartySize() + (r.getPartySize() != null && r.getPartySize() == 1 ? " persona" : " personas")
                + " · " + (r.getReservationType() == ReservationType.VIP ? "VIP" : "normal")
                + " · " + statusLabel(r.getStatus());
    }

    public String reservationList(List<ReservationEntity> list) {
        String lines = list.stream().map(r -> "• " + reservationLine(r)).collect(Collectors.joining("\n"));
        return "Estas son tus reservas:\n\n" + lines;
    }

    public String noReservations() {
        return "No encuentro reservas activas a tu nombre. Si quieres hacer una, dime para cuántas personas y qué día 😊";
    }

    public String whichReservation(List<ReservationEntity> list, String verb) {
        String lines = list.stream().map(r -> "• " + reservationLine(r)).collect(Collectors.joining("\n"));
        return "Tienes varias reservas activas:\n\n" + lines + "\n\n¿Cuál quieres " + verb + "? Dime el número (por ejemplo #"
                + list.get(0).getReservationNumber() + ").";
    }

    public String askWhatToChange(ReservationEntity r) {
        return "Esta es tu reserva:\n" + reservationLine(r) + "\n\n¿Qué quieres cambiar? Puedes decirme la fecha, "
                + "la hora o el número de personas.";
    }

    public String modifyPrompt(ReservationEntity r, LocalDate date, LocalTime time, int party,
                               ReservationType type, String customerName, PriceQuote price) {
        return modifyPrompt(r, date, time, party, type, customerName, price,
                r.getCelebrationType(), r.getHonorees());
    }

    public String modifyPrompt(ReservationEntity r, LocalDate date, LocalTime time, int party,
                               ReservationType type, String customerName, PriceQuote price,
                               CelebrationType celebration, Integer honorees) {
        BigDecimal delta = price.totalPrice().subtract(r.getTotalPrice());
        StringBuilder sb = new StringBuilder("Este sería el cambio en tu reserva #")
                .append(r.getReservationNumber()).append(":\n\n")
                .append(summaryBlock(type, date, time, party, price, customerName, celebration, honorees));
        if (delta.signum() > 0) {
            sb.append("\n\nEl total sube ").append(money(delta)).append(" frente al valor anterior.");
        } else if (delta.signum() < 0) {
            sb.append("\n\nEl total baja ").append(money(delta.abs())).append(" frente al valor anterior.");
        }
        sb.append("\n\n¿Confirmo el cambio? Responde *sí* o *no*.");
        return sb.toString();
    }

    public String modified(ReservationEntity r, BigDecimal delta) {
        PriceQuote price = new PriceQuote(r.getReservationType(), r.getPartySize(), r.getUnitPrice(),
                r.getTotalPrice(), false);
        StringBuilder sb = new StringBuilder("¡Listo! Actualicé tu reserva *#").append(r.getReservationNumber())
                .append("* ✅\n\n").append(summaryBlock(r.getReservationType(), r.getSlotDate(), r.getSlotTime(),
                        r.getPartySize(), price, r.getCustomerName(), r.getCelebrationType(), r.getHonorees()));
        if (delta != null && delta.signum() != 0 && r.getStatus() == ReservationStatus.CONFIRMED) {
            sb.append("\n\nComo el valor cambió, un asesor te contactará para ajustar la diferencia.");
        } else if (r.getStatus() == ReservationStatus.PAYMENT_PENDING || r.getStatus() == ReservationStatus.PENDING) {
            sb.append("\n\n").append(paymentText(r));
        }
        return sb.toString();
    }

    public String cancelPrompt(ReservationEntity r) {
        return "¿Confirmas que quieres cancelar esta reserva?\n\n" + reservationLine(r)
                + "\n\nResponde *sí* para cancelarla o *no* para dejarla como está.";
    }

    /** Recordatorio del día anterior. */
    public String reminder(ReservationEntity r) {
        boolean paid = r.getTotalPrice() != null && r.getTotalPrice().signum() > 0;
        String first = r.getCustomerName() != null && !r.getCustomerName().isBlank()
                ? ", " + r.getCustomerName().trim().split("\\s+")[0] : "";
        StringBuilder sb = new StringBuilder("👋 ¡Hola").append(first).append("! Te recordamos tu reserva *#")
                .append(r.getReservationNumber()).append("* para *mañana, ").append(date(r.getSlotDate())).append("*");
        if (r.getSlotTime() != null) sb.append(" ").append(atTime(r.getSlotTime()));
        sb.append(", ").append(r.getPartySize()).append(r.getPartySize() != null && r.getPartySize() == 1 ? " persona." : " personas.");
        if (r.getStatus() == ReservationStatus.PAYMENT_PENDING || r.getStatus() == ReservationStatus.PENDING) {
            sb.append("\n\n⚠️ Tu reserva todavía está *pendiente de pago*. Envíanos el comprobante por aquí para mantener el cupo.");
        }
        sb.append("\n\n⏰ Te guardamos la mesa ").append(paid ? "30" : "15").append(" minutos después de la hora.")
                .append("\nSi no puedes venir, escribe *cancelar mi reserva* y liberamos el espacio.")
                .append("\n¡Te esperamos! 😊");
        return sb.toString();
    }

    public String cancelled(ReservationEntity r) {
        return "Listo, cancelé tu reserva *#" + r.getReservationNumber() + "* del " + date(r.getSlotDate())
                + ". Cuando quieras hacer otra, aquí estoy 😊";
    }

    // ── Comprobantes y notificaciones ─────────────────────────────────────

    public String receiptReceived(ReservationEntity r) {
        return "¡Gracias! Recibí tu comprobante para la reserva *#" + r.getReservationNumber()
                + "* 🙌 Un asesor lo va a validar y te avisaremos por aquí apenas quede confirmada.";
    }

    public String alreadyConfirmed(ReservationEntity r) {
        return "Tu reserva *#" + r.getReservationNumber() + "* ya está confirmada ✅ ¡Te esperamos el "
                + date(r.getSlotDate()) + " " + atTime(r.getSlotTime()) + "!";
    }

    public String askReceiptImage() {
        return "Claro, envíame aquí la foto o captura del comprobante de pago y la asocio a tu reserva.";
    }

    /** El cliente dice "ya pagué" pero no tiene nada pendiente de pago. */
    public String noPendingPayment() {
        return "No veo reservas pendientes de pago a tu nombre. Si ya pagaste, comparte el comprobante "
                + "con un asesor para que la marque como confirmada. 😊";
    }

    /** El comprobante ya está cargado y esperando revisión. */
    public String receiptInReview(ReservationEntity r) {
        return "Tu comprobante para la reserva *#" + r.getReservationNumber()
                + "* ya está en revisión. Te avisaremos apenas la confirmemos. 😊";
    }

    public String noReservationForReceipt() {
        return "Recibí tu archivo, pero no encuentro una reserva pendiente de pago a tu nombre. "
                + "Un asesor lo revisará y te escribirá pronto. 😊";
    }

    public String confirmedNotification(ReservationEntity r) {
        PriceQuote price = new PriceQuote(r.getReservationType(), r.getPartySize(), r.getUnitPrice(),
                r.getTotalPrice(), false);
        boolean paid = r.getTotalPrice() != null && r.getTotalPrice().signum() > 0;
        return "🎉 ¡Tu reserva *#" + r.getReservationNumber() + "* está *confirmada*!\n\n"
                + summaryBlock(r.getReservationType(), r.getSlotDate(), r.getSlotTime(), r.getPartySize(), price,
                r.getCustomerName(), r.getCelebrationType(), r.getHonorees())
                + "\n\n⏰ La mesa se guarda " + (paid ? "30" : "15") + " minutos después de la hora.\n"
                + "¡Te esperamos!";
    }

    public String receiptRejectedNotification(ReservationEntity r, String note) {
        StringBuilder sb = new StringBuilder("No pudimos validar el comprobante de tu reserva *#")
                .append(r.getReservationNumber()).append("*.");
        if (note != null && !note.isBlank()) sb.append("\nMotivo: ").append(note);
        sb.append("\n\nPor favor envíame de nuevo el comprobante de pago para mantener tu cupo.");
        return sb.toString();
    }

    public String expiredNotification(ReservationEntity r) {
        return "Tu reserva *#" + r.getReservationNumber() + "* del " + date(r.getSlotDate())
                + " venció porque no recibimos el pago y el cupo quedó disponible automáticamente. "
                + "Si todavía quieres reservar, escríbeme y la hacemos de nuevo 😊";
    }

    public String cancelledByAdminNotification(ReservationEntity r, String note) {
        String base = "Tu reserva *#" + r.getReservationNumber() + "* del " + date(r.getSlotDate())
                + " fue cancelada por el restaurante.";
        return (note != null && !note.isBlank() ? base + "\nMotivo: " + note : base)
                + "\nSi tienes dudas, escríbenos por aquí.";
    }

    public String adminReceiptReceived(ReservationEntity r) {
        return "🧾 Nuevo comprobante recibido\nReserva #" + r.getReservationNumber() + " · " + r.getCustomerName()
                + " (" + r.getPhoneNumber() + ")\n" + date(r.getSlotDate()) + " " + time(r.getSlotTime())
                + " · " + r.getPartySize() + " personas · " + money(r.getTotalPrice())
                + "\n\nPara confirmarla responde *#aprobar " + r.getReservationNumber() + "*"
                + "\nSi el pago no es válido: *#rechazar " + r.getReservationNumber() + " motivo*"
                + "\n(También puedes revisarlo en el panel → Reservas.)";
    }

    // ── Misceláneos ───────────────────────────────────────────────────────

    public String draftDiscarded() {
        return "Listo, no hice ninguna reserva. Si necesitas algo más, aquí estoy 😊";
    }

    public String systemError() {
        return "No pude consultar la disponibilidad en este momento. Dame un momento y vuelve a intentarlo.";
    }

    public String stillWithReservation(String question) {
        return question;
    }
}
