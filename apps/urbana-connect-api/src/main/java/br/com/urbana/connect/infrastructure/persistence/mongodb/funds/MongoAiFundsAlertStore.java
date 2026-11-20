package br.com.urbana.connect.infrastructure.persistence.mongodb.funds;

import br.com.urbana.connect.domain.funds.model.AiFundsAlert;
import br.com.urbana.connect.domain.funds.port.out.AiFundsAlertStore;
import org.springframework.dao.DuplicateKeyException;

public final class MongoAiFundsAlertStore implements AiFundsAlertStore {
    private final SpringDataAiFundsAlertRepository repository;

    public MongoAiFundsAlertStore(SpringDataAiFundsAlertRepository repository) {
        this.repository = repository;
    }

    @Override
    public boolean insertIfAbsent(AiFundsAlert alert) {
        try {
            repository.insert(toDocument(alert));
            return true;
        } catch (DuplicateKeyException duplicate) {
            return false;
        }
    }

    private AiFundsAlertDocument toDocument(AiFundsAlert alert) {
        AiFundsAlertDocument document = new AiFundsAlertDocument();
        document.setId(alert.id());
        document.setType(alert.type());
        document.setCycle(alert.cycle());
        document.setRemainingUsd(alert.remainingUsd());
        document.setMonthlyUsageUsd(alert.monthlyUsageUsd());
        document.setObservedAt(alert.observedAt());
        return document;
    }
}
