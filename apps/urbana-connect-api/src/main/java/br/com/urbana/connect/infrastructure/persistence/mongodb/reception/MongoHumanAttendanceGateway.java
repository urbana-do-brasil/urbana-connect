package br.com.urbana.connect.infrastructure.persistence.mongodb.reception;

import br.com.urbana.connect.domain.reception.model.HumanAttendance;
import br.com.urbana.connect.domain.reception.model.HumanAttendanceStatus;
import br.com.urbana.connect.domain.reception.port.out.HumanAttendanceGateway;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;

import java.util.List;
import java.util.Optional;

public final class MongoHumanAttendanceGateway implements HumanAttendanceGateway {
    private static final String COLLECTION = "reception_human_attendance";
    private final SpringDataHumanAttendanceRepository repository;
    private final MongoTemplate template;

    public MongoHumanAttendanceGateway(SpringDataHumanAttendanceRepository repository) {
        this(repository, null);
    }

    public MongoHumanAttendanceGateway(SpringDataHumanAttendanceRepository repository,
                                       MongoTemplate template) {
        this.repository = repository;
        this.template = template;
    }

    @Override
    public Optional<HumanAttendance> findByConversationId(String conversationId) {
        return repository.findById(conversationId).map(MongoHumanAttendanceGateway::toDomain);
    }

    @Override
    public HumanAttendance save(HumanAttendance attendance) {
        return toDomain(repository.save(toDocument(attendance)));
    }

    @Override
    public void deleteByConversationId(String conversationId) {
        repository.deleteById(conversationId);
    }

    @Override
    public boolean claim(HumanAttendance attendance) {
        if (template == null) {
            return HumanAttendanceGateway.super.claim(attendance);
        }
        try {
            template.insert(toDocument(attendance), COLLECTION);
            return true;
        } catch (DuplicateKeyException alreadyClaimed) {
            return false;
        }
    }

    @Override
    public List<HumanAttendance> findUnattributed() {
        if (template == null) {
            return List.of();
        }
        Query query = Query.query(unattributed());
        return template.find(query, HumanAttendanceDocument.class, COLLECTION).stream()
                .map(MongoHumanAttendanceGateway::toDomain)
                .toList();
    }

    @Override
    public boolean deleteUnattributed(String conversationId) {
        if (template == null) {
            return HumanAttendanceGateway.super.deleteUnattributed(conversationId);
        }
        Query query = Query.query(new Criteria().andOperator(
                Criteria.where("_id").is(conversationId), unattributed()));
        return template.remove(query, COLLECTION).getDeletedCount() > 0;
    }

    @Override
    public boolean deleteIfOwnedBy(String conversationId, String operatorId) {
        if (template == null) {
            return HumanAttendanceGateway.super.deleteIfOwnedBy(conversationId, operatorId);
        }
        if (operatorId == null || operatorId.isBlank()) {
            return false;
        }
        Query query = Query.query(Criteria.where("_id").is(conversationId)
                .and("operatorId").is(operatorId)
                .and("status").is(HumanAttendanceStatus.ASSUMED.name()));
        return template.remove(query, COLLECTION).getDeletedCount() > 0;
    }

    @Override
    public List<HumanAttendance> findByOperatorId(String operatorId) {
        if (template == null || operatorId == null || operatorId.isBlank()) {
            return HumanAttendanceGateway.super.findByOperatorId(operatorId);
        }
        Query query = Query.query(Criteria.where("operatorId").is(operatorId)
                .and("status").is(HumanAttendanceStatus.ASSUMED.name()));
        return template.find(query, HumanAttendanceDocument.class, COLLECTION).stream()
                .map(MongoHumanAttendanceGateway::toDomain)
                .toList();
    }

    @Override
    public boolean releaseOwnedBy(String conversationId, String operatorId) {
        if (template == null) {
            return HumanAttendanceGateway.super.releaseOwnedBy(conversationId, operatorId);
        }
        if (operatorId == null || operatorId.isBlank()) {
            return false;
        }
        Query query = Query.query(Criteria.where("_id").is(conversationId)
                .and("operatorId").is(operatorId)
                .and("status").is(HumanAttendanceStatus.ASSUMED.name()));
        return template.remove(query, COLLECTION).getDeletedCount() > 0;
    }

    @Override
    public boolean releaseIfUnchanged(HumanAttendance expected) {
        if (template == null) {
            return HumanAttendanceGateway.super.releaseIfUnchanged(expected);
        }
        Criteria criteria = new Criteria("_id").is(expected.conversationId())
                .and("status").is(expected.status().name())
                .and("assumedAt").is(expected.assumedAt())
                .and("updatedAt").is(expected.updatedAt());
        if (expected.operatorId() == null) {
            criteria = criteria.andOperator(new Criteria().orOperator(
                    Criteria.where("operatorId").exists(false),
                    Criteria.where("operatorId").is(null),
                    Criteria.where("operatorId").is("")));
        } else {
            criteria = criteria.and("operatorId").is(expected.operatorId());
        }
        return template.remove(Query.query(criteria), COLLECTION).getDeletedCount() > 0;
    }

    private static Criteria unattributed() {
        return new Criteria().orOperator(
                Criteria.where("operatorId").exists(false),
                Criteria.where("operatorId").is(null),
                Criteria.where("operatorId").is(""));
    }

    private static HumanAttendanceDocument toDocument(HumanAttendance attendance) {
        HumanAttendanceDocument document = new HumanAttendanceDocument();
        document.setConversationId(attendance.conversationId());
        document.setStatus(attendance.status());
        document.setOperatorId(attendance.operatorId());
        document.setAssumedAt(attendance.assumedAt());
        document.setUpdatedAt(attendance.updatedAt());
        return document;
    }

    private static HumanAttendance toDomain(HumanAttendanceDocument document) {
        return new HumanAttendance(document.getConversationId(), document.getStatus(),
                document.getOperatorId(), document.getAssumedAt(), document.getUpdatedAt());
    }
}
