package br.com.urbana.connect.infrastructure.notice;

import br.com.urbana.connect.domain.notice.model.NoticeDeliveryReceipt;
import br.com.urbana.connect.domain.notice.model.OutboundNotice;
import br.com.urbana.connect.domain.notice.port.out.NoticeTransport;

/**
 * Default transport. It proves that no paid send is activated by enabling the
 * outbox alone; it never calls Meta or any provider.
 */
public final class DisabledNoticeTransport implements NoticeTransport {

    @Override
    public NoticeDeliveryReceipt send(OutboundNotice notice) {
        return NoticeDeliveryReceipt.rejected("DELIVERY_NOT_CONFIGURED");
    }
}
