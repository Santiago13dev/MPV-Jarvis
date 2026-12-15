package com.whatsappmvp.application.owner;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Utilidades puras (sin Spring) para el modo dueño: números de teléfono y lectura de comandos. */
public final class OwnerText {

    // Solo "Chat #12": los resúmenes también traen "#104" (número de reserva) y no deben elegir un chat
    private static final Pattern CHAT_REF = Pattern.compile("chat\\s*#\\s?(\\d{1,6})", Pattern.CASE_INSENSITIVE);
    private static final Pattern NUMBERED = Pattern.compile("^#\\s?(\\d{1,6})(?:\\s+(.*))?$", Pattern.DOTALL);

    private OwnerText() {}

    public static String digits(String s) {
        return s == null ? "" : s.replaceAll("[^0-9]", "");
    }

    /**
     * ¿Es el mismo celular? Compara los últimos 10 dígitos para tolerar "3142617362" vs "573142617362"
     * o "+57 314 261 7362". Exige al menos 10 dígitos para no confundir números cortos.
     */
    public static boolean sameNumber(String a, String b) {
        String da = digits(a);
        String db = digits(b);
        if (da.length() < 10 || db.length() < 10) return false;
        return da.substring(da.length() - 10).equals(db.substring(db.length() - 10));
    }

    /** JID de WhatsApp para un número colombiano escrito con o sin indicativo. */
    public static String toJid(String phone) {
        String d = digits(phone);
        if (d.length() == 10 && d.startsWith("3")) d = "57" + d;
        return d + "@s.whatsapp.net";
    }

    /** "573001112233" → "300 111 2233". Los identificadores ocultos de WhatsApp (@lid) no se muestran. */
    public static String prettyPhone(String phone) {
        String d = digits(phone);
        if (d.length() == 12 && d.startsWith("573")) d = d.substring(2);
        if (d.length() == 10 && d.startsWith("3")) {
            return d.substring(0, 3) + " " + d.substring(3, 6) + " " + d.substring(6);
        }
        // Los identificadores ocultos de WhatsApp (@lid) suelen tener 14-15 dígitos: no son un teléfono
        return d.length() >= 11 && d.length() <= 13 ? "+" + d : "número oculto";
    }

    /** El "Chat #12" del aviso que el dueño está respondiendo. */
    public static Optional<Integer> chatRef(String text) {
        if (text == null) return Optional.empty();
        Matcher m = CHAT_REF.matcher(text);
        return m.find() ? Optional.of(Integer.parseInt(m.group(1))) : Optional.empty();
    }

    /** "#12 hola" → (12, "hola"); "#12" → (12, null). */
    public static Optional<Numbered> numbered(String text) {
        if (text == null) return Optional.empty();
        Matcher m = NUMBERED.matcher(text.trim());
        if (!m.matches()) return Optional.empty();
        String rest = m.group(2) != null && !m.group(2).isBlank() ? m.group(2).trim() : null;
        return Optional.of(new Numbered(Integer.parseInt(m.group(1)), rest));
    }

    /** Palabra del comando sin "#", acentos ni mayúsculas: "#Mañana" → "manana". */
    public static String commandWord(String text) {
        String t = text.trim();
        if (!t.startsWith("#")) return "";
        String word = t.substring(1).trim().split("\\s+", 2)[0].toLowerCase();
        return java.text.Normalizer.normalize(word, java.text.Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "");
    }

    /** Lo que va después de la palabra del comando ("#fin 12" → "12"). */
    public static String commandArg(String text) {
        String[] parts = text.trim().substring(1).trim().split("\\s+", 2);
        return parts.length > 1 ? parts[1].trim() : "";
    }

    public static String shorten(String s, int max) {
        if (s == null) return "";
        String one = s.replaceAll("\\s+", " ").trim();
        return one.length() <= max ? one : one.substring(0, max - 1) + "…";
    }

    public record Numbered(int number, String text) {}
}
