package br.com.urbana.connect.domain.notice.port.out;

import br.com.urbana.connect.domain.notice.model.OutboundNotice;
import br.com.urbana.connect.domain.notice.model.NoticeDeliveryReceipt;

/**
 * Outbound channel seam. Implementations must distinguish a known rejection
 * from an uncertain acceptance; they must never retry by themselves.
 */
public interface NoticeTransport {
    NoticeDeliveryReceipt send(OutboundNotice notice);
}
