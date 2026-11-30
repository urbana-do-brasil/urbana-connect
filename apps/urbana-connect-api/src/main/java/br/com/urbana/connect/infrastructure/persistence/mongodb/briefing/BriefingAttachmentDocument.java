package br.com.urbana.connect.infrastructure.persistence.mongodb.briefing;

import br.com.urbana.connect.domain.briefing.model.BriefingAttachmentKind;
import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;
import java.util.List;

@Data
@Document(collection = "briefing_attachments")
public class BriefingAttachmentDocument {
    @Id
    private String id;
    @Indexed
    private String briefingId;
    private BriefingAttachmentKind kind;
    /** Official-form upload question that owns this file, when scoped. */
    private String questionId;
    private String storageKey;
    private String contentType;
    private long sizeBytes;
    private Instant createdAt;
    private long version;
    /**
     * Object keys replaced in this attachment slot. They are recorded in the
     * same conditional update that wins the replacement, so retention can
     * delete an orphan only when it is safely attributable to this briefing.
     */
    private List<String> supersededStorageKeys;
}
