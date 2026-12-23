package br.com.urbana.connect.infrastructure.persistence.mongodb.reception;

import br.com.urbana.connect.domain.reception.model.HumanAttendanceStatus;
import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

@Data
@Document(collection = "reception_human_attendance")
public class HumanAttendanceDocument {
    @Id
    private String conversationId;
    private HumanAttendanceStatus status;
    private String operatorId;
    private Instant assumedAt;
    private Instant updatedAt;
}
