package com.whatsappmvp.application.service;

import com.whatsappmvp.application.reservation.ColombianHolidays;

import java.text.Normalizer;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.TextStyle;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Pattern;

/**
 * "¿Están abiertos hoy?" / "¿abren mañana?": se responde con la fecha real, sin FAQ fija ni IA.
 * El restaurante abre sábados, domingos y lunes festivos desde las 11:30 AM y la comida se va acabando
 * hacia las 5:00 PM.
 */
public final class OpeningHours {

    public static final LocalTime OPENS = LocalTime.of(11, 30);
    public static final LocalTime FOOD_RUNS_OUT = LocalTime.of(17, 0);

    private static final Pattern TODAY = Pattern.compile(
            ".*\\b(abren hoy|abierto hoy|abiertos hoy|atienden hoy|hay servicio hoy|estan abiertos|esta abierto|"
            + "estan atendiendo|ya abrieron|abrieron hoy|hoy abren|hoy atienden|hoy estan abiertos|abren ahorita|"
            + "estan abiertos ahorita|ya estan abiertos)\\b.*");
    private static final Pattern TOMORROW = Pattern.compile(
            ".*\\b(abren manana|atienden manana|manana abren|manana atienden|abierto manana|abiertos manana)\\b.*");

    private static final Pattern NIGHT = Pattern.compile(".*\\b(noche|nocturno|nocturna|de noche)\\b.*");
    private static final Pattern OPEN_QUESTION = Pattern.compile(
            ".*\\b(abren|abre|abierto|abiertos|atienden|atencion|servicio|horario|trabajan|funcionan|cierran|"
            + "ir|vamos|podemos|puedo|comer|cenar|hay)\\b.*");
    public static final String NIGHT_ANSWER = "En la noche no atendemos ningún día 🌙 Abrimos sábados, domingos y "
            + "lunes festivos desde las 11:30 AM, y la comida se va acabando hacia las 5:00 PM. ¡Te esperamos de día! 🐷";

    private OpeningHours() {
    }

    public static boolean isOpenDay(LocalDate d) {
        DayOfWeek w = d.getDayOfWeek();
        return w == DayOfWeek.SATURDAY || w == DayOfWeek.SUNDAY || ColombianHolidays.isHolidayMonday(d);
    }

    public static LocalDate nextOpenDay(LocalDate from) {
        LocalDate d = from;
        while (!isOpenDay(d)) d = d.plusDays(1);
        return d;
    }

    /** Respuesta para "¿abren hoy?" / "¿abren mañana?", o vacío si el mensaje no pregunta eso. */
    public static Optional<String> answer(String message, LocalDateTime now) {
        if (message == null) return Optional.empty();
        String n = Normalizer.normalize(message.toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").replaceAll("[^a-z0-9 ]", " ").replaceAll("\\s+", " ").trim();
        LocalDate today = now.toLocalDate();
        // "¿abren en la noche?" / "¿atienden de noche?" (el saludo "buenas noches" no cuenta)
        String sinSaludo = n.replaceAll("\\bbuen(as|a)? noches?\\b", " ");
        if (NIGHT.matcher(sinSaludo).matches() && OPEN_QUESTION.matcher(sinSaludo).matches()) {
            return Optional.of(NIGHT_ANSWER);
        }
        if (TOMORROW.matcher(n).matches()) {
            LocalDate tomorrow = today.plusDays(1);
            if (isOpenDay(tomorrow)) {
                return Optional.of("¡Sí! Mañana " + day(tomorrow) + " abrimos desde las 11:30 AM hasta agotar existencias "
                        + "(la comida se va acabando hacia las 5:00 PM). ¡Te esperamos! 🐷");
            }
            return Optional.of("Mañana " + day(tomorrow) + " no abrimos 🙏 Atendemos sábados, domingos y lunes festivos "
                    + "desde las 11:30 AM. El próximo día es el " + dayWithDate(nextOpenDay(tomorrow)) + ".");
        }
        if (!TODAY.matcher(n).matches()) return Optional.empty();

        if (!isOpenDay(today)) {
            return Optional.of("Hoy " + day(today) + " no abrimos 🙏 Atendemos sábados, domingos y lunes festivos "
                    + "desde las 11:30 AM. El próximo día es el " + dayWithDate(nextOpenDay(today)) + ". ¡Te esperamos!");
        }
        LocalTime t = now.toLocalTime();
        if (t.isBefore(OPENS)) {
            return Optional.of("¡Sí! Hoy abrimos a las *11:30 AM* y atendemos hasta agotar existencias "
                    + "(la comida se va acabando hacia las 5:00 PM). ¡Te esperamos! 🐷");
        }
        if (t.isBefore(FOOD_RUNS_OUT)) {
            return Optional.of("¡Sí! Estamos abiertos 🐷 Atendemos hasta agotar existencias: la comida se va acabando "
                    + "hacia las 5:00 PM, así que te recomendamos venir pronto.");
        }
        return Optional.of("Hoy abrimos desde las 11:30 AM, pero a esta hora puede que ya no quede comida 🙏 "
                + "Te esperamos el " + dayWithDate(nextOpenDay(today.plusDays(1))) + " desde las 11:30 AM.");
    }

    private static String day(LocalDate d) {
        return d.getDayOfWeek().getDisplayName(TextStyle.FULL, new Locale("es", "CO"));
    }

    private static String dayWithDate(LocalDate d) {
        return day(d) + " " + d.getDayOfMonth() + " de "
                + d.getMonth().getDisplayName(TextStyle.FULL, new Locale("es", "CO"));
    }
}
