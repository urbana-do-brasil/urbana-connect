package br.com.urbana.connect.domain.scheduling.port.out;

import br.com.urbana.connect.domain.scheduling.model.SchedulingDeliveryReceipt;
import br.com.urbana.connect.domain.scheduling.model.SchedulingLinkMessage;

/**
 * Outbound seam for the approved-briefing link. This ticket ships only a
 * disabled adapter and a fake transport in tests; #78 owns real WhatsApp
 * delivery and paid templates.
 */
public interface SchedulingLinkSender {

    SchedulingDeliveryReceipt send(SchedulingLinkMessage message, String renderedText);
}
