package br.com.urbana.connect.infrastructure.persistence.mongodb.reception;

import br.com.urbana.connect.domain.reception.model.HumanAttendance;
import br.com.urbana.connect.domain.reception.model.HumanAttendanceStatus;
import com.mongodb.client.result.DeleteResult;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class MongoHumanAttendanceGatewayTest {
    private static final String COLLECTION = "reception_human_attendance";
    private static final Instant NOW = Instant.parse("2026-11-19T12:00:00Z");

    @Test
    void mapsTheAssumedAttendanceRecordAndDeletesOnRelease() {
        SpringDataHumanAttendanceRepository repository = mock(SpringDataHumanAttendanceRepository.class);
        HumanAttendance attendance = HumanAttendance.assumed("conversation-1", NOW);
        HumanAttendanceDocument document = new HumanAttendanceDocument();
        document.setConversationId(attendance.conversationId());
        document.setStatus(attendance.status());
        document.setAssumedAt(attendance.assumedAt());
        document.setUpdatedAt(attendance.updatedAt());
        when(repository.findById("conversation-1")).thenReturn(Optional.of(document));
        when(repository.save(any(HumanAttendanceDocument.class))).thenAnswer(invocation -> invocation.getArgument(0));
        MongoHumanAttendanceGateway gateway = new MongoHumanAttendanceGateway(repository, mock(MongoTemplate.class));

        assertThat(gateway.findByConversationId("conversation-1"))
                .get().extracting(HumanAttendance::status).isEqualTo(HumanAttendanceStatus.ASSUMED);
        assertThat(gateway.save(attendance).assumedAt()).isEqualTo(NOW);

        gateway.deleteByConversationId("conversation-1");

        verify(repository).deleteById("conversation-1");
    }

    @Test
    void claimsWithAUniqueInsertWithoutReadingOrOverwritingTheExistingOwner() {
        SpringDataHumanAttendanceRepository repository = mock(SpringDataHumanAttendanceRepository.class);
        MongoTemplate template = mock(MongoTemplate.class);
        when(template.insert(any(HumanAttendanceDocument.class), eq(COLLECTION)))
                .thenThrow(new DuplicateKeyException("already claimed"));
        MongoHumanAttendanceGateway gateway = new MongoHumanAttendanceGateway(repository, template);

        assertThat(gateway.claim(HumanAttendance.assumedBy("conversation-1", "operator-1", NOW))).isFalse();
        verifyNoInteractions(repository);
    }

    @Test
    void confirmsReturnWithOneConditionalDeleteAndKeepsAnAttendanceOwnedBySomeoneElse() {
        SpringDataHumanAttendanceRepository repository = mock(SpringDataHumanAttendanceRepository.class);
        MongoTemplate template = mock(MongoTemplate.class);
        when(template.remove(any(Query.class), eq(COLLECTION))).thenReturn(DeleteResult.acknowledged(0));
        MongoHumanAttendanceGateway gateway = new MongoHumanAttendanceGateway(repository, template);

        assertThat(gateway.deleteIfOwnedBy("conversation-1", "operator-1")).isFalse();

        ArgumentCaptor<Query> query = ArgumentCaptor.forClass(Query.class);
        verify(template).remove(query.capture(), eq(COLLECTION));
        assertThat(query.getValue().getQueryObject())
                .containsEntry("_id", "conversation-1")
                .containsEntry("operatorId", "operator-1")
                .containsEntry("status", HumanAttendanceStatus.ASSUMED.name());
        verifyNoInteractions(repository);
    }
}
