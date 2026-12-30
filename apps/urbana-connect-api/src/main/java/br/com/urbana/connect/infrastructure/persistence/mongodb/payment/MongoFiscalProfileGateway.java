package br.com.urbana.connect.infrastructure.persistence.mongodb.payment;

import br.com.urbana.connect.domain.payment.model.FiscalAddress;
import br.com.urbana.connect.domain.payment.model.FiscalProfile;
import br.com.urbana.connect.domain.payment.port.out.FiscalProfileGateway;

import java.util.Optional;

public final class MongoFiscalProfileGateway implements FiscalProfileGateway {
    private final SpringDataFiscalProfileRepository repository;

    public MongoFiscalProfileGateway(SpringDataFiscalProfileRepository repository) {
        this.repository = repository;
    }

    @Override
    public Optional<FiscalProfile> findByConversationId(String conversationId) {
        return repository.findByConversationId(conversationId).map(this::toDomain);
    }

    @Override
    public FiscalProfile save(FiscalProfile profile) {
        return toDomain(repository.save(toDocument(profile)));
    }

    @Override
    public boolean updatePhone(String profileId, String phone, java.time.Instant now) {
        return repository.updatePhone(profileId, phone, now) == 1;
    }

    @Override
    public void flagReview(String id) {
        repository.flagReview(id);
    }

    @Override
    public Optional<FiscalProfile> findPendingReview(String id) {
        return repository.findByIdAndReviewPendingTrue(id).map(this::toDomain);
    }

    @Override
    public boolean pendingReview(String id) {
        return repository.existsByIdAndReviewPendingTrue(id);
    }

    @Override
    public boolean reviewedByFinance(String id) {
        return repository.existsByIdAndReviewedAtNotNull(id);
    }

    @Override
    public Optional<FiscalProfile> findReviewedByFinance(String id) {
        return repository.findByIdAndReviewedAtNotNull(id).map(this::toDomain);
    }

    @Override
    public java.util.List<FiscalProfile> pendingReviews() {
        return repository.findByReviewPendingTrueOrderByCreatedAtAsc().stream().map(this::toDomain).toList();
    }

    @Override
    public boolean reopenReview(String id, String expectedCustomerId, java.time.Instant now) {
        return repository.reopenReview(id, expectedCustomerId, now) == 1;
    }

    @Override
    public boolean bindCustomer(FiscalProfile profile, boolean reviewed) {
        return (reviewed
                ? repository.release(profile.id(), profile.asaasCustomerId(), profile.updatedAt())
                : repository.link(profile.id(), profile.asaasCustomerId(), profile.updatedAt())) == 1;
    }

    private FiscalProfileDocument toDocument(FiscalProfile profile) {
        FiscalProfileDocument document = new FiscalProfileDocument();
        document.setId(profile.id());
        document.setConversationId(profile.conversationId());
        document.setContactId(profile.contactId());
        document.setPersonType(profile.personType());
        document.setName(profile.name());
        document.setTaxId(profile.taxId());
        document.setEmail(profile.email());
        document.setPhone(profile.phone());
        document.setPostalCode(profile.address().postalCode());
        document.setStreet(profile.address().street());
        document.setNumber(profile.address().number());
        document.setComplement(profile.address().complement());
        document.setDistrict(profile.address().district());
        document.setCity(profile.address().city());
        document.setState(profile.address().state());
        document.setCountry(profile.address().country());
        document.setAsaasCustomerId(profile.asaasCustomerId());
        document.setCreatedAt(profile.createdAt());
        document.setUpdatedAt(profile.updatedAt());
        return document;
    }

    private FiscalProfile toDomain(FiscalProfileDocument document) {
        return new FiscalProfile(document.getId(), document.getConversationId(),
                document.getContactId(), document.getPersonType(), document.getName(),
                document.getTaxId(), document.getEmail(), document.getPhone(),
                new FiscalAddress(document.getPostalCode(), document.getStreet(), document.getNumber(),
                        document.getComplement(), document.getDistrict(), document.getCity(),
                        document.getState(), document.getCountry()),
                document.getAsaasCustomerId(), document.getCreatedAt(), document.getUpdatedAt());
    }
}
