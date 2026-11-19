package br.com.urbana.connect.infrastructure.persistence.mongodb.funds;

import br.com.urbana.connect.domain.funds.model.AiFundsState;
import br.com.urbana.connect.domain.funds.port.out.AiFundsStateGateway;

import java.util.Optional;

public final class MongoAiFundsStateGateway implements AiFundsStateGateway {
    private final SpringDataAiFundsStateRepository repository;

    public MongoAiFundsStateGateway(SpringDataAiFundsStateRepository repository) {
        this.repository = repository;
    }

    @Override
    public Optional<AiFundsState> find() {
        return repository.findById(AiFundsState.SINGLETON_ID).map(this::toDomain);
    }

    @Override
    public AiFundsState save(AiFundsState state) {
        repository.save(toDocument(state));
        return state;
    }

    private AiFundsStateDocument toDocument(AiFundsState state) {
        AiFundsStateDocument document = new AiFundsStateDocument();
        document.setId(state.id());
        document.setCycle(state.cycle());
        document.setRemainingUsd(state.remainingUsd());
        document.setTotalCreditsUsd(state.totalCreditsUsd());
        document.setTotalUsageUsd(state.totalUsageUsd());
        document.setUsageMonth(state.usageMonth());
        document.setMonthUsageBaselineUsd(state.monthUsageBaselineUsd());
        document.setMonthlyUsageUsd(state.monthlyUsageUsd());
        document.setLowAlertSent(state.lowAlertSent());
        document.setExhaustedAlertSent(state.exhaustedAlertSent());
        document.setObservedAt(state.observedAt());
        document.setVersion(state.version());
        return document;
    }

    private AiFundsState toDomain(AiFundsStateDocument document) {
        return new AiFundsState(document.getId(), document.getCycle(), document.getRemainingUsd(),
                document.getTotalCreditsUsd(), document.getTotalUsageUsd(), document.getUsageMonth(),
                document.getMonthUsageBaselineUsd(), document.getMonthlyUsageUsd(),
                document.isLowAlertSent(), document.isExhaustedAlertSent(),
                document.getObservedAt(), document.getVersion());
    }
}
