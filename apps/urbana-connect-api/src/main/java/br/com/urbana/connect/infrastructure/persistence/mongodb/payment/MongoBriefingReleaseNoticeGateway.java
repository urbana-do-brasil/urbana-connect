package br.com.urbana.connect.infrastructure.persistence.mongodb.payment;

import br.com.urbana.connect.domain.payment.model.BriefingReleaseNotice;
import br.com.urbana.connect.domain.payment.port.out.BriefingReleaseNoticeGateway;
import org.springframework.dao.DuplicateKeyException;

import java.util.Optional;

public final class MongoBriefingReleaseNoticeGateway implements BriefingReleaseNoticeGateway {
    private final SpringDataBriefingReleaseNoticeRepository repository;

    public MongoBriefingReleaseNoticeGateway(SpringDataBriefingReleaseNoticeRepository repository) {
        this.repository = repository;
    }

    @Override
    public BriefingReleaseNotice recordIfAbsent(BriefingReleaseNotice notice) {
        try {
            return toDomain(repository.insert(toDocument(notice)));
        } catch (DuplicateKeyException duplicate) {
            return findByChargeId(notice.chargeId())
                    .orElseThrow(() -> new IllegalStateException("release notice exists without charge binding",
                            duplicate));
        }
    }

    @Override
    public Optional<BriefingReleaseNotice> findByChargeId(String chargeId) {
        return repository.findByChargeId(chargeId).map(this::toDomain);
    }

    @Override
    public long countByChargeId(String chargeId) {
        return repository.countByChargeId(chargeId);
    }

    private BriefingReleaseNoticeDocument toDocument(BriefingReleaseNotice notice) {
        BriefingReleaseNoticeDocument d = new BriefingReleaseNoticeDocument();
        d.setId(notice.id()); d.setChargeId(notice.chargeId()); d.setConversationId(notice.conversationId());
        d.setContactId(notice.contactId()); d.setStatus(notice.status()); d.setCreatedAt(notice.createdAt());
        return d;
    }

    private BriefingReleaseNotice toDomain(BriefingReleaseNoticeDocument d) {
        return new BriefingReleaseNotice(d.getId(), d.getChargeId(), d.getConversationId(), d.getContactId(),
                d.getStatus(), d.getCreatedAt());
    }
}
