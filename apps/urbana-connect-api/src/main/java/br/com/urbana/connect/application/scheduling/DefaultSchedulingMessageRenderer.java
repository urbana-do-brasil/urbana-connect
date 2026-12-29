package br.com.urbana.connect.application.scheduling;

import br.com.urbana.connect.domain.scheduling.model.SchedulingLinkMessage;

/**
 * Plain-text deterministic renderer used by the notification seam. It names
 * only the approved unit and carries the authoritative link; briefing answers,
 * measurements, files and the customer name stay out of the message.
 */
public final class DefaultSchedulingMessageRenderer implements SchedulingMessageRenderer {

    @Override
    public String render(SchedulingLinkMessage message) {
        String unit = message.environmentName() == null
                ? message.serviceName()
                : message.serviceName() + " (" + message.environmentName() + ")";
        return "Olá! Seu material de " + unit
                + " foi aprovado. Escolha o horário do bate-papo com a arquiteta pelo link: "
                + message.bookingUrl()
                + ". O link não confirma reserva até você escolher um horário no Google Agenda.";
    }
}
