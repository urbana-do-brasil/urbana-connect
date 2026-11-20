package br.com.urbana.connect.infrastructure.persistence.mongodb.briefing;

import br.com.urbana.connect.domain.briefing.model.BriefingAccessChallenge;
import br.com.urbana.connect.domain.briefing.model.BriefingAccessChallengeStatus;
import br.com.urbana.connect.domain.briefing.model.BriefingAccessSession;
import br.com.urbana.connect.domain.briefing.port.out.BriefingAccessGateway;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.time.Instant;
import java.util.Optional;

public final class MongoBriefingAccessGateway implements BriefingAccessGateway {
    private final SpringDataBriefingAccessChallengeRepository challenges;
    private final SpringDataBriefingAccessSessionRepository sessions;
    private final MongoTemplate template;

    public MongoBriefingAccessGateway(SpringDataBriefingAccessChallengeRepository challenges,
                                      SpringDataBriefingAccessSessionRepository sessions,
                                      MongoTemplate template) {
        this.challenges = challenges;
        this.sessions = sessions;
        this.template = template;
    }

    @Override
    public BriefingAccessChallenge createChallenge(BriefingAccessChallenge challenge) {
        return toDomain(challenges.insert(toDocument(challenge)));
    }

    @Override
    public Optional<BriefingAccessChallenge> findChallengeByPublicRef(String publicRef) {
        return challenges.findByPublicRef(publicRef).map(this::toDomain);
    }

    @Override
    public void revokePendingChallenges(String chargeId, String browserHash, Instant now) {
        Query query = Query.query(Criteria.where("chargeId").is(chargeId)
                .and("browserHash").is(browserHash)
                .and("status").is(BriefingAccessChallengeStatus.PENDING));
        template.updateMulti(query,
                new Update().set("status", BriefingAccessChallengeStatus.REVOKED).set("verifiedAt", now),
                BriefingAccessChallengeDocument.class);
    }

    @Override
    public BriefingAccessChallenge saveChallenge(BriefingAccessChallenge challenge) {
        return toDomain(challenges.save(toDocument(challenge)));
    }

    @Override
    public Optional<BriefingAccessSession> findSession(String chargeId, String browserHash) {
        return sessions.findByChargeIdAndBrowserHash(chargeId, browserHash).map(this::toDomain);
    }

    @Override
    public BriefingAccessSession saveSession(BriefingAccessSession session) {
        return toDomain(sessions.save(toDocument(session)));
    }

    private BriefingAccessChallengeDocument toDocument(BriefingAccessChallenge challenge) {
        BriefingAccessChallengeDocument document = new BriefingAccessChallengeDocument();
        document.setId(challenge.id());
        document.setChargeId(challenge.chargeId());
        document.setContactId(challenge.contactId());
        document.setBrowserHash(challenge.browserHash());
        document.setPublicRef(challenge.publicRef());
        document.setCodeHash(challenge.codeHash());
        document.setAttempts(challenge.attempts());
        document.setMaxAttempts(challenge.maxAttempts());
        document.setStatus(challenge.status());
        document.setCreatedAt(challenge.createdAt());
        document.setExpiresAt(challenge.expiresAt());
        document.setVerifiedAt(challenge.verifiedAt());
        return document;
    }

    private BriefingAccessChallenge toDomain(BriefingAccessChallengeDocument document) {
        return new BriefingAccessChallenge(document.getId(), document.getChargeId(), document.getContactId(),
                document.getBrowserHash(), document.getPublicRef(), document.getCodeHash(),
                document.getAttempts(), document.getMaxAttempts(), document.getStatus(),
                document.getCreatedAt(), document.getExpiresAt(), document.getVerifiedAt());
    }

    private BriefingAccessSessionDocument toDocument(BriefingAccessSession session) {
        BriefingAccessSessionDocument document = new BriefingAccessSessionDocument();
        document.setId(session.id());
        document.setChargeId(session.chargeId());
        document.setContactId(session.contactId());
        document.setBrowserHash(session.browserHash());
        document.setCreatedAt(session.createdAt());
        document.setExpiresAt(session.expiresAt());
        document.setRevokedAt(session.revokedAt());
        return document;
    }

    private BriefingAccessSession toDomain(BriefingAccessSessionDocument document) {
        return new BriefingAccessSession(document.getId(), document.getChargeId(), document.getContactId(),
                document.getBrowserHash(), document.getCreatedAt(), document.getExpiresAt(),
                document.getRevokedAt());
    }
}
