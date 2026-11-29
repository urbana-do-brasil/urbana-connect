package br.com.urbana.connect.infrastructure.persistence.mongodb.minorsconsent;

import br.com.urbana.connect.domain.minorsconsent.model.Cpf;
import br.com.urbana.connect.domain.minorsconsent.model.MinorConsentAcceptance;
import br.com.urbana.connect.domain.minorsconsent.port.out.MinorConsentAcceptanceGateway;

import java.time.LocalDate;
import java.util.Optional;

public final class MongoMinorConsentAcceptanceGateway implements MinorConsentAcceptanceGateway {
    private final SpringDataMinorConsentAcceptanceRepository repository;

    public MongoMinorConsentAcceptanceGateway(SpringDataMinorConsentAcceptanceRepository repository) {
        this.repository = repository;
    }

    @Override
    public Optional<MinorConsentAcceptance> findByRequestId(String requestId) {
        return repository.findByRequestId(requestId).map(this::toDomain);
    }

    @Override
    public Optional<MinorConsentAcceptance> findByContractingUnitIdAndOrderRevision(
            String contractingUnitId, long orderRevision) {
        return repository.findByContractingUnitIdAndOrderRevision(contractingUnitId, orderRevision)
                .map(this::toDomain);
    }

    @Override
    public Optional<MinorConsentAcceptance> findLatestByContractingUnitId(String contractingUnitId) {
        return repository.findFirstByContractingUnitIdOrderByAcceptedAtDesc(contractingUnitId)
                .map(this::toDomain);
    }

    @Override
    public MinorConsentAcceptance create(MinorConsentAcceptance acceptance) {
        return toDomain(repository.insert(toDocument(acceptance)));
    }

    private MinorConsentAcceptanceDocument toDocument(MinorConsentAcceptance acceptance) {
        MinorConsentAcceptanceDocument document = new MinorConsentAcceptanceDocument();
        document.setId(acceptance.id());
        document.setRequestId(acceptance.requestId());
        document.setRequestRevision(acceptance.requestRevision());
        document.setConversationId(acceptance.conversationId());
        document.setContactId(acceptance.contactId());
        document.setContractingUnitId(acceptance.contractingUnitId());
        document.setServiceType(acceptance.serviceType());
        document.setEnvironmentLabel(acceptance.environmentLabel());
        document.setOrderRevision(acceptance.orderRevision());
        document.setTermsVersion(acceptance.termsVersion());
        document.setTermsHash(acceptance.termsHash());
        document.setGuardianName(acceptance.guardianName());
        document.setGuardianCpf(acceptance.guardianCpf().digits());
        document.setGuardianAddress(acceptance.guardianAddress());
        document.setGuardianContact(acceptance.guardianContact());
        document.setGuardianEmail(acceptance.guardianEmail());
        document.setChildName(acceptance.childName());
        document.setChildBirthDate(acceptance.childBirthDate().toString());
        document.setDeclarationText(acceptance.declarationText());
        document.setAcceptedAt(acceptance.acceptedAt());
        document.setRecordedAt(acceptance.recordedAt());
        document.setVersion(acceptance.version());
        return document;
    }

    private MinorConsentAcceptance toDomain(MinorConsentAcceptanceDocument document) {
        return new MinorConsentAcceptance(document.getId(), document.getRequestId(),
                document.getRequestRevision(), document.getConversationId(), document.getContactId(),
                document.getContractingUnitId(), document.getServiceType(),
                document.getEnvironmentLabel(), document.getOrderRevision(), document.getTermsVersion(),
                document.getTermsHash(), document.getGuardianName(),
                Cpf.parse(document.getGuardianCpf()), document.getGuardianAddress(),
                document.getGuardianContact(), document.getGuardianEmail(), document.getChildName(),
                LocalDate.parse(document.getChildBirthDate()), document.getDeclarationText(),
                document.getAcceptedAt(), document.getRecordedAt(), document.getVersion());
    }
}
