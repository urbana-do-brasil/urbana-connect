package br.com.urbana.connect.infrastructure.persistence.mongodb.reception;

import br.com.urbana.connect.domain.reception.model.HumanAttendance;
import br.com.urbana.connect.domain.reception.model.HumanAttendanceStatus;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MongoHumanAttendanceGatewayTest {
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
        MongoHumanAttendanceGateway gateway = new MongoHumanAttendanceGateway(repository);

        assertThat(gateway.findByConversationId("conversation-1"))
                .get().extracting(HumanAttendance::status).isEqualTo(HumanAttendanceStatus.ASSUMED);
        assertThat(gateway.save(attendance).assumedAt()).isEqualTo(NOW);

        gateway.deleteByConversationId("conversation-1");

        verify(repository).deleteById("conversation-1");
    }
}
