package br.com.urbana.connect.infrastructure.scheduling;

import br.com.urbana.connect.domain.scheduling.model.SchedulingDeliveryReceipt;
import br.com.urbana.connect.domain.scheduling.model.SchedulingLinkMessage;
import br.com.urbana.connect.domain.scheduling.port.out.SchedulingLinkSender;

/**
 * Default-off transport. The link stays queued and is never reported as sent;
 * #78 wires the authorized WhatsApp delivery path into this port.
 */
public final class DisabledSchedulingLinkSender implements SchedulingLinkSender {

    @Override
    public SchedulingDeliveryReceipt send(SchedulingLinkMessage message, String renderedText) {
        return SchedulingDeliveryReceipt.rejected("DELIVERY_NOT_CONFIGURED");
    }
}
