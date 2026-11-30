package br.com.urbana.connect.infrastructure.persistence.mongodb.notice;

import lombok.Data;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

import java.time.Instant;

@Data
@Document(collection = "briefing_locators")
public class BriefingLocatorDocument {
    @Id
    private String id;
    private String chargeId;
    private String contractingUnitId;
    private String protectedUrl;
    private Instant createdAt;
}
