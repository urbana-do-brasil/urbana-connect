package br.com.urbana.connect.application.scheduling;

import br.com.urbana.connect.domain.scheduling.model.SchedulingLinkMessage;

/** Renders the approved-briefing link without using a paid WhatsApp template. */
public interface SchedulingMessageRenderer {

    String render(SchedulingLinkMessage message);
}
