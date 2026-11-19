package br.com.urbana.connect.infrastructure.persistence.mongodb.payment;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

@Data
@Document(collection = "briefing_release_notices")
public class BriefingReleaseNoticeDocument {
    @Id
    private String id;
    @Indexed(unique = true)
    private String chargeId;
    private String conversationId;
    private String contactId;
    private String status;
    private Instant createdAt;
}
