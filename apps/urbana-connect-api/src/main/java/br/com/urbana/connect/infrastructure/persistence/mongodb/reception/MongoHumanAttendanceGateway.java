package br.com.urbana.connect.infrastructure.persistence.mongodb.reception;

import br.com.urbana.connect.domain.reception.model.HumanAttendance;
import br.com.urbana.connect.domain.reception.port.out.HumanAttendanceGateway;

import java.util.Optional;

public final class MongoHumanAttendanceGateway implements HumanAttendanceGateway {
    private final SpringDataHumanAttendanceRepository repository;

    public MongoHumanAttendanceGateway(SpringDataHumanAttendanceRepository repository) {
        this.repository = repository;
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
