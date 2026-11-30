package br.com.urbana.connect.infrastructure.persistence.mongodb.payment;

import br.com.urbana.connect.domain.payment.model.FiscalFormRequest;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import java.time.Instant;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MongoFiscalFormGatewayTest {

    private static final Instant NOW = Instant.parse("2026-11-29T12:00:00Z");

    private final SpringDataFiscalFormRepository repository = mock(SpringDataFiscalFormRepository.class);
    private final MongoTemplate template = mock(MongoTemplate.class);
    private final MongoFiscalFormGateway gateway = new MongoFiscalFormGateway(repository, template);

    @Test
    void savingCopiesEveryFieldThroughTheDocument() {
        when(repository.save(any(FiscalFormRequestDocument.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));

        FiscalFormRequest saved = gateway.save(request(null));

        assertThat(saved).isEqualTo(request(null));
    }

    @Test
    void findsARequestByItsTokenHash() {
        when(repository.findByTokenHash("hash")).thenReturn(Optional.of(document(null)));

        assertThat(gateway.findByTokenHash("hash")).contains(request(null));
    }

    @Test
    void anUnknownTokenHashIsEmpty() {
        when(repository.findByTokenHash("missing")).thenReturn(Optional.empty());

        assertThat(gateway.findByTokenHash("missing")).isEmpty();
    }

    @Test
    void markUsedReturnsTheFreshDocument() {
        FiscalFormRequest used = request(NOW);
        when(template.findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(FiscalFormRequestDocument.class)))
                .thenReturn(document(NOW));

        assertThat(gateway.markUsed(used)).isEqualTo(used);
    }

    @Test
    void markUsedKeepsTheOriginalWhenAnotherWriterWonTheRace() {
        FiscalFormRequest used = request(NOW);
        when(template.findAndModify(any(Query.class), any(Update.class),
                any(FindAndModifyOptions.class), eq(FiscalFormRequestDocument.class)))
                .thenReturn(null);

        assertThat(gateway.markUsed(used)).isEqualTo(used);
    }

    private static FiscalFormRequest request(Instant usedAt) {
        return new FiscalFormRequest("form-1", "hash", "contact-1", "conversation-1",
                NOW.plusSeconds(3600), usedAt, NOW);
    }

    private static FiscalFormRequestDocument document(Instant usedAt) {
        FiscalFormRequestDocument document = new FiscalFormRequestDocument();
        document.setId("form-1");
        document.setTokenHash("hash");
        document.setContactId("contact-1");
        document.setConversationId("conversation-1");
        document.setExpiresAt(NOW.plusSeconds(3600));
        document.setUsedAt(usedAt);
        document.setCreatedAt(NOW);
        return document;
    }
}
