package br.com.urbana.connect.infrastructure.persistence.mongodb.briefing;

import br.com.urbana.connect.domain.briefing.model.PhotoPublication;
import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.CompoundIndex;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

@Data
@Document(collection = "briefing_drafts")
@CompoundIndex(name = "briefing_review_queue", def = "{'status': 1, 'architectId': 1, 'submittedAt': 1}")
public class BriefingDraftDocument {
    @Id
    private String id;
    private String chargeId;
    @Indexed(unique = true)
    private String contractingUnitId;
    private String conversationId;
    private String contactId;
    private String serviceType;
    private String formVersion;
    private String architectId;
    private String environmentName;
    private BigDecimal widthMeters;
    private BigDecimal lengthMeters;
    private BigDecimal ceilingMeters;
    private String notes;
    /** Official-form answers keyed by stable question id. */
    private Map<String, List<String>> answers;
    private String status;
    private Instant submittedAt;
    private Instant reviewedAt;
    private String reviewedBy;
    private List<String> missingItems;
    private List<String> correctionFields;
    private List<String> correctionQuestionIds;
    private long revision;
    private Instant createdAt;
    private Instant updatedAt;
    private long version;
    private PhotoPublication photoPublication;
}
