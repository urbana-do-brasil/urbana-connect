package br.com.urbana.connect.infrastructure.persistence.mongodb.notice;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

@Data
@Document(collection = "notice_preferences")
public class NoticePreferenceDocument {
    @Id
    private String id;
    @Indexed
    private String contactId;
    @Indexed
    private String contractingUnitId;
    private String conversationId;
    private String termsPresentationId;
    private String status;
    private Instant offeredAt;
    private String offerMessageId;
    private String choiceMessageId;
    private String choiceEventId;
    private String choiceTextExact;
    private Instant decidedAt;
    private long version;
}
