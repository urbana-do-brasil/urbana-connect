package br.com.urbana.connect.infrastructure.persistence.mongodb.briefing;

import br.com.urbana.connect.domain.briefing.model.BriefingAttachmentKind;
import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

@Data
@Document(collection = "briefing_attachments")
public class BriefingAttachmentDocument {
    @Id
    private String id;
    @Indexed
    private String briefingId;
    private BriefingAttachmentKind kind;
    private String storageKey;
    private String contentType;
    private long sizeBytes;
    private Instant createdAt;
    private long version;
}
