package com.whatsappmvp.application.reservation;

import com.whatsappmvp.application.reservation.AvailabilityModels.PriceQuote;
import com.whatsappmvp.domain.enums.CelebrationType;
import com.whatsappmvp.domain.enums.ReservationType;
import com.whatsappmvp.infrastructure.persistence.entity.RestaurantSettingsEntity;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

/**
 * Única fuente de verdad del precio.
 *
 * NORMAL: precio base (0 por defecto = solo guardar el espacio) + paquete de celebración si aplica.
 * VIP: valor fijo por el espacio completo + paquete de celebración si aplica.
 * Paquete de celebración (igual para NORMAL y VIP): celebrationPrice (decoración + postre,
 * cubre 1 homenajeado) + extraHonoreePrice por cada homenajeado adicional.
 * El LLM jamás calcula ni decide el total.
 */
@Component
public class ReservationPricing {

    public PriceQuote quote(ReservationType type, int partySize, RestaurantSettingsEntity s) {
        return quote(type, partySize, null, null, s);
    }

    public PriceQuote quote(ReservationType type, int partySize, CelebrationType celebration,
                            Integer honorees, RestaurantSettingsEntity s) {
        BigDecimal total = type == ReservationType.VIP
                ? safe(s.getVipPrice())
                : safe(s.getNormalPrice());

        if (celebration != null && celebration.isCelebration()) {
            int people = Math.max(1, honorees != null ? honorees : 1);
            // Decoración + postre: $40.000 (cubre 1 homenajeado) + $10.000 por cada adicional.
            // Aplica igual a NORMAL y VIP; el VIP ya sumó su base ($100.000 por reservar el espacio).
            total = total.add(safe(s.getCelebrationPrice()));
            total = total.add(safe(s.getExtraHonoreePrice()).multiply(BigDecimal.valueOf(people - 1)));
        }
        return new PriceQuote(type, partySize, total, total, false);
    }

    private BigDecimal safe(BigDecimal value) {
        return value != null ? value : BigDecimal.ZERO;
    }
}
