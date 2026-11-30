package br.com.urbana.connect.application.briefing;

import br.com.urbana.connect.application.notice.OperationalNoticeService;
import br.com.urbana.connect.application.payment.BriefingPageService;
import br.com.urbana.connect.application.reception.CommercialPolicyService;
import br.com.urbana.connect.domain.briefing.model.BriefingArchitectPrincipal;
import br.com.urbana.connect.domain.briefing.model.BriefingAttachment;
import br.com.urbana.connect.domain.briefing.model.BriefingAttachmentKind;
import br.com.urbana.connect.domain.briefing.model.BriefingDraft;
import br.com.urbana.connect.domain.briefing.model.BriefingFormDefinition;
import br.com.urbana.connect.domain.briefing.model.BriefingRetention;
import br.com.urbana.connect.domain.briefing.port.out.BriefingAttachmentGateway;
import br.com.urbana.connect.domain.briefing.port.out.BriefingDraftGateway;
import br.com.urbana.connect.domain.briefing.port.out.BriefingFileStorage;
import br.com.urbana.connect.domain.briefing.port.out.BriefingRetentionGateway;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;

import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * Unit guards for the fail-closed briefing draft branches that are expensive or
 * racy to reach through the HTTP integration harness: locked states, lost
 * compare-and-set transitions, invalid review input, malformed uploads,
 * retention tombstones and optional notifier failures.
 *
 * <p>Happy paths stay in {@code BriefingReviewIntegrationTest}; this suite uses
 * mocked gateways, real domain records, the real form catalog and a fixed
 * clock to pin each error vocabulary exactly once.</p>
 */
@ExtendWith(MockitoExtension.class)
class BriefingDraftServiceTest {
    private static final Instant NOW = Instant.parse("2026-11-30T12:00:00Z");
    private static final String UNIT = "unit-1";
    private static final String OTHER_UNIT = "unit-2";
    private static final String DRAFT_ID = "briefing-1";
    private static final String CHARGE_ID = "charge-1";
    private static final String CONVERSATION_ID = "conversation-1";
    private static final String CONTACT_ID = "contact-1";
    private static final String ARCHITECT_ID = "architect-1";
    private static final String SERVICE_TYPE = "DECOR_INTERIORES";
    private static final BriefingArchitectPrincipal PRINCIPAL =
            new BriefingArchitectPrincipal(ARCHITECT_ID, "Architect One");
    private static final BriefingArchitectPrincipal OTHER_PRINCIPAL =
            new BriefingArchitectPrincipal("architect-other", "Other Architect");
    private static final BriefingPageService.BriefingAccess ACCESS = new BriefingPageService.BriefingAccess(
            true, true, false, "scope", CHARGE_ID, "item-1", UNIT, SERVICE_TYPE, "Sala",
            CONVERSATION_ID, CONTACT_ID, "terms-1", NOW);
    private static final BriefingPageService.BriefingAccess UNKNOWN_ACCESS =
            new BriefingPageService.BriefingAccess(true, true, false, "scope", CHARGE_ID, "item-1",
                    "unit-unknown", "UNKNOWN", "Sala", CONVERSATION_ID, CONTACT_ID, "terms-1", NOW);

    @Mock
    private BriefingDraftGateway drafts;
    @Mock
    private BriefingAttachmentGateway attachments;
    @Mock
    private BriefingRetentionGateway retentions;
    @Mock
    private BriefingFileStorage storage;
    @Mock
    private BriefingReviewNotifier reviewNotifier;
    @Mock
    private BriefingCorrectionNotifier correctionNotifier;
    @Mock
    private OperationalNoticeService operationalNotices;

    private final BriefingFormCatalog forms = new BriefingFormCatalog();
    private final CommercialPolicyService catalog = new CommercialPolicyService();

    private BriefingProperties properties;
    private BriefingDraftService service;

    @BeforeEach
    void setUp() {
        properties = new BriefingProperties();
        properties.setMaxPhotoBytes(16);
        properties.setMaxVideoBytes(16);
        properties.setMaxDocumentBytes(16);
        service = newService(Optional.empty(), Optional.empty());
    }

    // ---------------------------------------------------------------- save

    @Test
    void saveRejectsLockedDraftsAndInvalidContent() {
        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.of(awaitingDraft()));
        assertFailure(() -> service.save(ACCESS, content("Sala", 1, 1)), BriefingException.Code.BRIEFING_LOCKED);

        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.of(approvedDraft()));
        assertFailure(() -> service.save(ACCESS, content("Sala", 1, 1)), BriefingException.Code.BRIEFING_LOCKED);

        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.of(editableDraft(Map.of())));
        assertFailure(() -> service.save(ACCESS,
                new BriefingDraftService.DraftContent("Sala", new BigDecimal("101"), BigDecimal.ONE,
                        null, null)), BriefingException.Code.INVALID);
        assertFailure(() -> service.save(ACCESS,
                new BriefingDraftService.DraftContent("Sala", new BigDecimal("1.234"), BigDecimal.ONE,
                        null, null)), BriefingException.Code.INVALID);
        assertFailure(() -> service.save(ACCESS,
                new BriefingDraftService.DraftContent("Sala", BigDecimal.ONE, BigDecimal.ZERO,
                        null, null)), BriefingException.Code.INVALID);
        assertFailure(() -> service.save(ACCESS,
                new BriefingDraftService.DraftContent("Sala", BigDecimal.ONE, BigDecimal.ONE,
                        null, "x".repeat(2001))), BriefingException.Code.INVALID);
        assertFailure(() -> service.save(ACCESS,
                new BriefingDraftService.DraftContent("x".repeat(121), BigDecimal.ONE, BigDecimal.ONE,
                        null, null)), BriefingException.Code.INVALID);
        assertFailure(() -> service.save(ACCESS,
                new BriefingDraftService.DraftContent("Sala", BigDecimal.ONE, BigDecimal.ONE, null, null,
                        Map.of("unknown-question", List.of("value")))), BriefingException.Code.INVALID);
        String notAnOption = "not an option";
        assertFailure(() -> service.save(ACCESS,
                new BriefingDraftService.DraftContent("Sala", BigDecimal.ONE, BigDecimal.ONE, null, null,
                        Map.of("s1-q2", List.of(notAnOption)))), BriefingException.Code.INVALID);

        verify(drafts, never()).updateContent(anyString(), anyLong(), any(), any(), any(), any(), any(),
                any(), any());
    }

    @Test
    void saveFailsClosedWhenTheConditionalUpdateLosesTheRace() {
        BriefingDraft editable = editableDraft(Map.of());
        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.of(editable));
        when(drafts.updateContent(eq(DRAFT_ID), eq(0L), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(Optional.empty());

        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.of(awaitingDraft()));
        assertFailure(() -> service.save(ACCESS, content("Sala", 3, 4)),
                BriefingException.Code.BRIEFING_LOCKED);

        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.empty());
        assertFailure(() -> service.save(ACCESS, content("Sala", 3, 4)),
                BriefingException.Code.NOT_FOUND);

        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.of(editableDraft(Map.of())));
        assertFailureWithMessage(() -> service.save(ACCESS, content("Sala", 3, 4)),
                BriefingException.Code.INVALID, "reload the draft");

        BriefingDraft updated = editable.withContent("Sala", dec(3), dec(4), null, "nota", Map.of(), NOW);
        when(drafts.updateContent(eq(DRAFT_ID), eq(0L), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(Optional.of(updated));
        BriefingDraftService.StateView saved = service.save(ACCESS,
                new BriefingDraftService.DraftContent("Sala", dec(3), dec(4), null, "nota",
                        Map.of("s1-q2", List.of())));
        assertThat(saved.draft().version()).isEqualTo(1);
        assertThat(saved.draft().answers()).isEmpty();
    }

    @Test
    void saveCorrectionRejectsEveryUnrequestedField() {
        BriefingDraft measurementsOnly = changesRequestedDraft(List.of("MEASUREMENTS"), List.of(),
                Map.of(), 4);
        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.of(measurementsOnly));

        assertFailureDetails(() -> service.save(ACCESS, content("Cozinha", 3, 4)),
                BriefingException.Code.BRIEFING_FIELD_NOT_REQUESTED, List.of("environmentName"));
        assertFailureDetails(() -> service.save(ACCESS,
                        new BriefingDraftService.DraftContent("Sala", dec(3), dec(4), null, "mudou")),
                BriefingException.Code.BRIEFING_FIELD_NOT_REQUESTED, List.of("notes"));

        BriefingFormDefinition.Question question = forms.formFor(SERVICE_TYPE).orElseThrow()
                .question("s1-q2");
        String option = question.options().get(0).label();
        assertFailureDetails(() -> service.save(ACCESS,
                        new BriefingDraftService.DraftContent("Sala", dec(3), dec(4), null, null,
                                Map.of("s1-q2", List.of(option)))),
                BriefingException.Code.BRIEFING_FIELD_NOT_REQUESTED, List.of("answers.s1-q2"));

        BriefingDraft notesOnly = changesRequestedDraft(List.of("NOTES"), List.of(), Map.of(), 4);
        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.of(notesOnly));
        assertFailureDetails(() -> service.save(ACCESS, content("Sala", 3.6, 4)),
                BriefingException.Code.BRIEFING_FIELD_NOT_REQUESTED, List.of("widthMeters"));
        assertFailureDetails(() -> service.save(ACCESS, content("Sala", 3, 4.1)),
                BriefingException.Code.BRIEFING_FIELD_NOT_REQUESTED, List.of("lengthMeters"));
        assertFailureDetails(() -> service.save(ACCESS,
                        new BriefingDraftService.DraftContent("Sala", dec(3), dec(4), new BigDecimal("2.5"), null)),
                BriefingException.Code.BRIEFING_FIELD_NOT_REQUESTED, List.of("ceilingMeters"));

        verify(drafts, never()).updateCorrectionContent(anyString(), anyLong(), any(), any(), any(), any(),
                any(), any(), any());
    }

    @Test
    void saveCorrectionIsANoOpWithoutChangesAndFailsClosedOnAStaleVersion() {
        BriefingDraft draft = changesRequestedDraft(List.of("MEASUREMENTS"), List.of(), Map.of(), 4);
        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.of(draft));

        BriefingDraftService.StateView unchanged = service.save(ACCESS, content("Sala", 3, 4));
        assertThat(unchanged.draft().status()).isEqualTo(BriefingDraft.CHANGES_REQUESTED);
        verify(drafts, never()).updateCorrectionContent(anyString(), anyLong(), any(), any(), any(), any(),
                any(), any(), any());

        when(drafts.updateCorrectionContent(anyString(), anyLong(), any(), any(), any(), any(), any(),
                any(), any())).thenReturn(Optional.empty());

        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.of(draft));
        assertFailureWithMessage(() -> service.save(ACCESS, content("Sala", 5, 4)),
                BriefingException.Code.INVALID, "reload the correction");

        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.of(
                changesRequestedDraft(List.of(), List.of(), Map.of(), 5)));
        assertFailure(() -> service.save(ACCESS, content("Sala", 5, 4)),
                BriefingException.Code.BRIEFING_CORRECTION_NOT_AVAILABLE);

        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.of(editableDraft(Map.of())));
        assertFailure(() -> service.save(ACCESS, content("Sala", 5, 4)),
                BriefingException.Code.BRIEFING_LOCKED);

        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.empty());
        assertFailure(() -> service.save(ACCESS, content("Sala", 5, 4)),
                BriefingException.Code.NOT_FOUND);

        BriefingDraft corrected = draft.corrected("Sala", dec(3.6), dec(4), null, null, Map.of(), NOW);
        when(drafts.updateCorrectionContent(eq(DRAFT_ID), eq(4L), any(), any(), any(), any(), any(),
                any(), any())).thenReturn(Optional.of(corrected));
        BriefingDraftService.StateView saved = service.save(ACCESS, content("Sala", 3.6, 4));
        assertThat(saved.draft().version()).isEqualTo(5);
        assertThat(saved.draft().widthMeters()).isEqualByComparingTo("3.6");

        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.of(
                changesRequestedDraft(List.of(), List.of(), Map.of(), 5)));
        assertFailure(() -> service.save(ACCESS, content("Sala", 3.6, 4)),
                BriefingException.Code.BRIEFING_CORRECTION_NOT_AVAILABLE);
    }

    // -------------------------------------------------------------- submit

    @Test
    void submitIsIdempotentAndRejectsIncompleteCorrections() {
        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.of(awaitingDraft()));
        BriefingDraftService.StateView duplicate = service.submit(ACCESS);
        assertThat(duplicate.draft().status()).isEqualTo(BriefingDraft.AWAITING_REVIEW);
        verify(drafts, never()).submitForReview(anyString(), anyLong(), any());

        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.of(
                changesRequestedDraft(List.of(), List.of(), Map.of(), 1)));
        assertFailure(() -> service.submit(ACCESS),
                BriefingException.Code.BRIEFING_CORRECTION_NOT_AVAILABLE);

        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.of(
                changesRequestedDraft(List.of("VIDEO"), List.of(), requiredAnswers(), 1)));
        when(attachments.findByBriefingId(DRAFT_ID)).thenReturn(List.of(photoAttachment("s5-q7", 0)));
        assertFailureDetails(() -> service.submit(ACCESS),
                BriefingException.Code.BRIEFING_INCOMPLETE, List.of("VIDEO"));

        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.of(
                editableDraft(Map.of(), null, null)));
        assertIncomplete(() -> service.submit(ACCESS), "MEASUREMENTS");

        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.of(editableDraft(Map.of())));
        when(attachments.findByBriefingId(DRAFT_ID)).thenReturn(List.of());
        assertIncomplete(() -> service.submit(ACCESS), "PHOTOS");
    }

    @Test
    void submitFailsClosedWhenDraftOrCorrectionTransitionLosesTheRace() {
        BriefingDraft editable = editableDraft(requiredAnswers());
        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.of(editable));
        when(attachments.findByBriefingId(DRAFT_ID)).thenReturn(List.of(photoAttachment("s5-q7", 0)));
        when(drafts.submitForReview(eq(DRAFT_ID), eq(0L), any())).thenReturn(Optional.empty());

        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.of(awaitingDraft()));
        assertThat(service.submit(ACCESS).draft().status()).isEqualTo(BriefingDraft.AWAITING_REVIEW);

        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.of(editableDraft(requiredAnswers())));
        assertFailure(() -> service.submit(ACCESS), BriefingException.Code.INVALID);

        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.of(approvedDraft()));
        assertFailure(() -> service.submit(ACCESS), BriefingException.Code.BRIEFING_LOCKED);

        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.empty());
        assertFailure(() -> service.submit(ACCESS), BriefingException.Code.NOT_FOUND);

        BriefingDraft correction = changesRequestedDraft(List.of("MEASUREMENTS"), List.of(),
                requiredAnswers(), 3);
        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.of(correction));
        when(drafts.resubmitForReview(eq(DRAFT_ID), eq(3L), any())).thenReturn(Optional.empty());

        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.of(awaitingDraft()));
        assertThat(service.submit(ACCESS).draft().status()).isEqualTo(BriefingDraft.AWAITING_REVIEW);

        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.of(correction));
        assertFailureWithMessage(() -> service.submit(ACCESS), BriefingException.Code.INVALID,
                "reload and try again");

        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.of(editableDraft(requiredAnswers())));
        assertFailure(() -> service.submit(ACCESS), BriefingException.Code.BRIEFING_LOCKED);

        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.empty());
        assertFailure(() -> service.submit(ACCESS), BriefingException.Code.NOT_FOUND);

        when(drafts.resubmitForReview(eq(DRAFT_ID), eq(3L), any()))
                .thenReturn(Optional.of(awaitingDraft()));
        assertThat(service.submit(ACCESS).draft().status()).isEqualTo(BriefingDraft.AWAITING_REVIEW);
    }

    // -------------------------------------------------------------- upload

    @Test
    void uploadRejectsUnknownQuestionsUnsupportedTypesAndLimits() {
        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.of(editableDraft(Map.of())));
        when(storage.enabled()).thenReturn(true);

        assertFailure(() -> service.upload(ACCESS, BriefingAttachmentKind.PHOTO, "missing-question", jpeg()),
                BriefingException.Code.INVALID);
        assertFailure(() -> service.upload(ACCESS, BriefingAttachmentKind.PHOTO, "s1-q2", jpeg()),
                BriefingException.Code.INVALID);
        assertFailure(() -> service.upload(ACCESS, BriefingAttachmentKind.DOCUMENT, null, pdf()),
                BriefingException.Code.UNSUPPORTED_FILE_TYPE);
        assertFailure(() -> service.upload(ACCESS, BriefingAttachmentKind.DOCUMENT, "s5-q5", pdf()),
                BriefingException.Code.UNSUPPORTED_FILE_TYPE);
        assertFailure(() -> service.upload(ACCESS, BriefingAttachmentKind.PHOTO, null, new byte[0]),
                BriefingException.Code.UNSUPPORTED_FILE_TYPE);
        assertFailure(() -> service.upload(ACCESS, BriefingAttachmentKind.PHOTO, null, oversizedJpeg()),
                BriefingException.Code.FILE_TOO_LARGE);
        assertFailure(() -> service.upload(ACCESS, BriefingAttachmentKind.PHOTO, null,
                "not-an-image".getBytes(StandardCharsets.US_ASCII)),
                BriefingException.Code.UNSUPPORTED_FILE_TYPE);
        assertFailure(() -> service.upload(ACCESS, BriefingAttachmentKind.PHOTO, null, new byte[]{0x01}),
                BriefingException.Code.UNSUPPORTED_FILE_TYPE);
        assertFailure(() -> service.upload(ACCESS, BriefingAttachmentKind.PHOTO, null, pdf()),
                BriefingException.Code.UNSUPPORTED_FILE_TYPE);
        assertFailure(() -> service.upload(ACCESS, BriefingAttachmentKind.VIDEO, null, jpeg()),
                BriefingException.Code.UNSUPPORTED_FILE_TYPE);

        when(attachments.countByBriefingIdAndKind(DRAFT_ID, "PHOTO")).thenReturn(10L);
        assertFailure(() -> service.upload(ACCESS, BriefingAttachmentKind.PHOTO, null, jpeg()),
                BriefingException.Code.ATTACHMENT_LIMIT_REACHED);

        when(attachments.countByBriefingIdAndKind(DRAFT_ID, "VIDEO")).thenReturn(10L);
        assertFailure(() -> service.upload(ACCESS, BriefingAttachmentKind.VIDEO, null, mp4()),
                BriefingException.Code.ATTACHMENT_LIMIT_REACHED);

        when(attachments.countByBriefingIdAndKind(DRAFT_ID, "PHOTO")).thenReturn(0L);
        when(attachments.countByBriefingIdAndQuestionId(DRAFT_ID, "s5-q7")).thenReturn(10L);
        assertFailure(() -> service.upload(ACCESS, BriefingAttachmentKind.PHOTO, "s5-q7", jpeg()),
                BriefingException.Code.ATTACHMENT_LIMIT_REACHED);

        when(storage.enabled()).thenReturn(false);
        assertFailure(() -> service.upload(ACCESS, BriefingAttachmentKind.PHOTO, null, jpeg()),
                BriefingException.Code.STORAGE_UNAVAILABLE);
    }

    @Test
    void uploadRejectsLockedDraftsAndUnrequestedSlots() {
        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.of(awaitingDraft()));
        assertFailure(() -> service.upload(ACCESS, BriefingAttachmentKind.PHOTO, null, jpeg()),
                BriefingException.Code.BRIEFING_LOCKED);

        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.of(
                changesRequestedDraft(List.of(), List.of(), Map.of(), 1)));
        assertFailure(() -> service.upload(ACCESS, BriefingAttachmentKind.PHOTO, null, jpeg()),
                BriefingException.Code.BRIEFING_CORRECTION_NOT_AVAILABLE);

        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.of(
                changesRequestedDraft(List.of("MEASUREMENTS"), List.of(), Map.of(), 1)));
        assertFailureDetails(() -> service.upload(ACCESS, BriefingAttachmentKind.PHOTO, null, jpeg()),
                BriefingException.Code.BRIEFING_FIELD_NOT_REQUESTED, List.of("PHOTOS"));

        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.of(
                changesRequestedDraft(List.of("PHOTOS"), List.of(), Map.of(), 1)));
        assertFailureDetails(() -> service.upload(ACCESS, BriefingAttachmentKind.DOCUMENT, "s5-q7", pdf()),
                BriefingException.Code.BRIEFING_FIELD_NOT_REQUESTED, List.of("FORM_ANSWERS"));

        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.of(
                changesRequestedDraft(List.of("FORM_ANSWERS"), List.of("s5-q5"), Map.of(), 1)));
        assertFailureDetails(() -> service.upload(ACCESS, BriefingAttachmentKind.PHOTO, "s5-q7", jpeg()),
                BriefingException.Code.BRIEFING_FIELD_NOT_REQUESTED, List.of("answers.s5-q7"));
    }

    @Test
    void uploadFailsClosedOnStorageRetentionAndConcurrentTransitions() throws Exception {
        BriefingDraft draft = editableDraft(Map.of());
        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.of(draft));
        when(storage.enabled()).thenReturn(true);

        doThrow(new IOException("disk full")).when(storage).store(anyString(), any());
        assertFailure(() -> service.upload(ACCESS, BriefingAttachmentKind.PHOTO, null, jpeg()),
                BriefingException.Code.STORAGE_UNAVAILABLE);
        doNothing().when(storage).store(anyString(), any());

        when(retentions.findByContractingUnitId(UNIT)).thenReturn(Optional.empty(), Optional.empty(),
                Optional.empty(), Optional.of(disposedRetention(DRAFT_ID, UNIT)));
        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.of(draft));
        assertFailure(() -> service.upload(ACCESS, BriefingAttachmentKind.PHOTO, null, jpeg()),
                BriefingException.Code.NOT_FOUND);
        verify(storage).delete(anyString());
        clearInvocations(storage);

        when(retentions.findByContractingUnitId(UNIT)).thenReturn(Optional.empty());
        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.of(awaitingDraft()));
        assertFailure(() -> service.upload(ACCESS, BriefingAttachmentKind.PHOTO, null, jpeg()),
                BriefingException.Code.BRIEFING_LOCKED);
        verify(storage).delete(anyString());
        clearInvocations(storage);

        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.of(draft));
        when(attachments.save(any())).thenThrow(new IllegalStateException("write failed"));
        assertThatThrownBy(() -> service.upload(ACCESS, BriefingAttachmentKind.PHOTO, null, jpeg()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("write failed");
        verify(storage).delete(anyString());
        clearInvocations(storage, attachments);

        doAnswer(invocation -> invocation.getArgument(0)).when(attachments).save(any());
        when(retentions.findByContractingUnitId(UNIT)).thenReturn(Optional.empty(), Optional.empty(),
                Optional.empty(), Optional.empty(), Optional.of(disposedRetention(DRAFT_ID, UNIT)));
        ArgumentCaptor<BriefingAttachment> saved = ArgumentCaptor.forClass(BriefingAttachment.class);
        assertFailure(() -> service.upload(ACCESS, BriefingAttachmentKind.PHOTO, null, jpeg()),
                BriefingException.Code.NOT_FOUND);
        verify(attachments).save(saved.capture());
        verify(attachments).deleteByIdAndBriefingId(saved.getValue().id(), DRAFT_ID);
        verify(storage).delete(saved.getValue().storageKey());

        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.empty());
        when(drafts.create(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(retentions.findByContractingUnitId(UNIT)).thenReturn(Optional.empty(), Optional.empty(),
                Optional.of(disposedRetention("briefing-created", UNIT)));
        assertFailure(() -> service.upload(ACCESS, BriefingAttachmentKind.PHOTO, null, jpeg()),
                BriefingException.Code.NOT_FOUND);
        verify(drafts).deleteById(anyString());
    }

    @Test
    void uploadAcceptsDetectedMediaTypesAndReleasedDocumentQuestions() throws Exception {
        BriefingDraft editable = editableDraft(Map.of());
        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.of(editable));
        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.of(editable));
        when(storage.enabled()).thenReturn(true);
        doAnswer(invocation -> invocation.getArgument(0)).when(attachments).save(any());

        BriefingAttachment photo = service.upload(ACCESS, BriefingAttachmentKind.PHOTO, jpeg());
        assertThat(photo.contentType()).isEqualTo("image/jpeg");
        assertThat(photo.storageKey()).endsWith(".jpg");

        BriefingAttachment png = service.upload(ACCESS, BriefingAttachmentKind.PHOTO, png());
        assertThat(png.contentType()).isEqualTo("image/png");
        assertThat(png.storageKey()).endsWith(".png");

        BriefingAttachment webp = service.upload(ACCESS, BriefingAttachmentKind.PHOTO, webp());
        assertThat(webp.contentType()).isEqualTo("image/webp");
        assertThat(webp.storageKey()).endsWith(".webp");

        BriefingAttachment webm = service.upload(ACCESS, BriefingAttachmentKind.VIDEO, webm());
        assertThat(webm.contentType()).isEqualTo("video/webm");
        assertThat(webm.storageKey()).endsWith(".webm");

        BriefingAttachment mov = service.upload(ACCESS, BriefingAttachmentKind.VIDEO, mov());
        assertThat(mov.contentType()).isEqualTo("video/quicktime");
        assertThat(mov.storageKey()).endsWith(".mov");

        BriefingAttachment mp4 = service.upload(ACCESS, BriefingAttachmentKind.VIDEO, "s5-q5", mp4());
        assertThat(mp4.contentType()).isEqualTo("video/mp4");
        assertThat(mp4.storageKey()).endsWith(".mp4");

        BriefingDraft documentDraft = changesRequestedDraft(List.of("FORM_ANSWERS"),
                List.of("s5-q7"), Map.of(), 2);
        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.of(documentDraft));
        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.of(documentDraft));
        BriefingAttachment document = service.upload(ACCESS, BriefingAttachmentKind.DOCUMENT,
                "s5-q7", pdf());
        assertThat(document.contentType()).isEqualTo("application/pdf");
        assertThat(document.storageKey()).endsWith(".pdf");
        assertThat(document.questionId()).isEqualTo("s5-q7");
    }

    // ------------------------------------------------------------- replace

    @Test
    void replaceRejectsLockedDraftsUnrequestedSlotsAndInvalidFiles() throws Exception {
        assertFailure(() -> service.replace(ACCESS, "  ", jpeg()), BriefingException.Code.NOT_FOUND);
        verifyNoInteractions(drafts, attachments);

        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.of(
                changesRequestedDraft(List.of("PHOTOS"), List.of(), Map.of(), 2)));
        when(attachments.findByIdAndBriefingId("file-1", DRAFT_ID)).thenReturn(Optional.empty());
        assertFailure(() -> service.replace(ACCESS, "file-1", jpeg()),
                BriefingException.Code.NOT_FOUND);

        when(attachments.findByIdAndBriefingId("file-1", DRAFT_ID))
                .thenReturn(Optional.of(photoAttachment(null, 0)));

        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.of(editableDraft(Map.of())));
        assertFailure(() -> service.replace(ACCESS, "file-1", jpeg()),
                BriefingException.Code.BRIEFING_LOCKED);

        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.of(
                changesRequestedDraft(List.of(), List.of(), Map.of(), 2)));
        assertFailure(() -> service.replace(ACCESS, "file-1", jpeg()),
                BriefingException.Code.BRIEFING_CORRECTION_NOT_AVAILABLE);

        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.of(
                changesRequestedDraft(List.of("VIDEO"), List.of(), Map.of(), 2)));
        assertFailureDetails(() -> service.replace(ACCESS, "file-1", jpeg()),
                BriefingException.Code.BRIEFING_FIELD_NOT_REQUESTED, List.of("PHOTOS"));

        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.of(
                changesRequestedDraft(List.of("FORM_ANSWERS"), List.of("s5-q5"), Map.of(), 2)));
        when(attachments.findByIdAndBriefingId("file-1", DRAFT_ID))
                .thenReturn(Optional.of(photoAttachment("s5-q7", 0)));
        assertFailureDetails(() -> service.replace(ACCESS, "file-1", jpeg()),
                BriefingException.Code.BRIEFING_FIELD_NOT_REQUESTED, List.of("answers.s5-q7"));

        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.of(
                changesRequestedDraft(List.of("PHOTOS"), List.of(), Map.of(), 2)));
        when(attachments.findByIdAndBriefingId("file-1", DRAFT_ID))
                .thenReturn(Optional.of(photoAttachment(null, 0)));
        assertFailure(() -> service.replace(ACCESS, "file-1", jpeg()),
                BriefingException.Code.STORAGE_UNAVAILABLE);

        when(storage.enabled()).thenReturn(true);
        doThrow(new IOException("disk full")).when(storage).store(anyString(), any());
        assertFailure(() -> service.replace(ACCESS, "file-1", jpeg()),
                BriefingException.Code.STORAGE_UNAVAILABLE);
        assertFailure(() -> service.replace(ACCESS, "file-1", new byte[0]),
                BriefingException.Code.UNSUPPORTED_FILE_TYPE);
        assertFailure(() -> service.replace(ACCESS, "file-1", oversizedJpeg()),
                BriefingException.Code.FILE_TOO_LARGE);
        assertFailure(() -> service.replace(ACCESS, "file-1",
                "not-an-image".getBytes(StandardCharsets.US_ASCII)),
                BriefingException.Code.UNSUPPORTED_FILE_TYPE);
        assertFailure(() -> service.replace(ACCESS, "file-1", pdf()),
                BriefingException.Code.UNSUPPORTED_FILE_TYPE);
    }

    @Test
    void replaceFailsClosedOnStaleSlotsAndCleansUpRejectedObjects() {
        BriefingDraft allowed = changesRequestedDraft(List.of("PHOTOS"), List.of(), Map.of(), 2);
        BriefingAttachment existing = photoAttachment(null, 0);
        BriefingAttachment candidate = new BriefingAttachment("file-1", DRAFT_ID,
                BriefingAttachmentKind.PHOTO, "stored-new", "image/jpeg", jpeg().length, NOW, 1,
                null, List.of());
        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.of(allowed));
        when(attachments.findByIdAndBriefingId("file-1", DRAFT_ID)).thenReturn(Optional.of(existing));
        when(storage.enabled()).thenReturn(true);

        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.of(editableDraft(Map.of())));
        assertFailure(() -> service.replace(ACCESS, "file-1", jpeg()),
                BriefingException.Code.BRIEFING_LOCKED);
        verify(storage).delete(anyString());
        clearInvocations(storage);

        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.of(
                changesRequestedDraft(List.of("PHOTOS"), List.of(), Map.of(), 3)));
        assertFailure(() -> service.replace(ACCESS, "file-1", jpeg()),
                BriefingException.Code.BRIEFING_FILE_CHANGED);
        verify(storage).delete(anyString());
        clearInvocations(storage);

        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.of(
                changesRequestedDraft(List.of(), List.of(), Map.of(), 2)));
        assertFailure(() -> service.replace(ACCESS, "file-1", jpeg()),
                BriefingException.Code.BRIEFING_CORRECTION_NOT_AVAILABLE);
        verify(storage).delete(anyString());
        clearInvocations(storage);

        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.of(
                changesRequestedDraft(List.of("VIDEO"), List.of(), Map.of(), 2)));
        assertFailureDetails(() -> service.replace(ACCESS, "file-1", jpeg()),
                BriefingException.Code.BRIEFING_FIELD_NOT_REQUESTED, List.of("PHOTOS"));
        verify(storage).delete(anyString());
        clearInvocations(storage);

        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.empty());
        assertFailure(() -> service.replace(ACCESS, "file-1", jpeg()),
                BriefingException.Code.NOT_FOUND);
        verify(storage).delete(anyString());
        clearInvocations(storage);

        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.of(allowed));
        when(attachments.replace(eq("file-1"), eq(0L), eq("stored-1"), any())).thenReturn(Optional.empty());
        assertFailure(() -> service.replace(ACCESS, "file-1", jpeg()),
                BriefingException.Code.BRIEFING_FILE_CHANGED);
        verify(storage).delete(anyString());
        clearInvocations(storage);

        when(attachments.replace(eq("file-1"), eq(0L), eq("stored-1"), any()))
                .thenThrow(new IllegalStateException("cas failed"));
        assertThatThrownBy(() -> service.replace(ACCESS, "file-1", jpeg()))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("cas failed");
        verify(storage).delete(anyString());
        clearInvocations(storage);

        when(attachments.replace(eq("file-1"), eq(0L), eq("stored-1"), any()))
                .thenReturn(Optional.of(candidate));
        when(retentions.findByContractingUnitId(UNIT)).thenReturn(Optional.empty(), Optional.empty(),
                Optional.empty(), Optional.of(disposedRetention(DRAFT_ID, UNIT)));
        assertFailure(() -> service.replace(ACCESS, "file-1", jpeg()),
                BriefingException.Code.NOT_FOUND);
        clearInvocations(storage);

        when(retentions.findByContractingUnitId(UNIT)).thenReturn(Optional.empty());
        doThrow(new IllegalStateException("old object locked")).when(storage).delete("stored-1");
        BriefingAttachment replaced = service.replace(ACCESS, "file-1", jpeg());
        assertThat(replaced.storageKey()).isEqualTo("stored-new");
        verify(storage).delete("stored-1");
    }

    // ------------------------------------------------------- access control

    @Test
    void accessFilesAndArchitectQueueFailClosedUnderRetentionAndAssignment() throws IOException {
        BriefingAttachment attachment = photoAttachment(null, 0);
        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.of(awaitingDraft()));

        when(retentions.findByContractingUnitId(UNIT))
                .thenReturn(Optional.of(disposedRetention(DRAFT_ID, UNIT)));
        assertFailure(() -> service.state(ACCESS), BriefingException.Code.NOT_FOUND);
        assertFailure(() -> service.customerFile(ACCESS, "file-1"), BriefingException.Code.NOT_FOUND);
        assertFailure(() -> service.architectView(PRINCIPAL, DRAFT_ID), BriefingException.Code.NOT_FOUND);
        assertFailure(() -> service.architectFile(PRINCIPAL, DRAFT_ID, "file-1"),
                BriefingException.Code.NOT_FOUND);
        assertFailure(() -> service.form(ACCESS), BriefingException.Code.NOT_FOUND);

        when(retentions.findByContractingUnitId(UNIT)).thenReturn(Optional.empty());

        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.empty());
        assertFailure(() -> service.customerFile(ACCESS, "file-1"), BriefingException.Code.NOT_FOUND);

        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.of(awaitingDraft()));
        when(attachments.findByIdAndBriefingId("file-1", DRAFT_ID)).thenReturn(Optional.empty());
        assertFailure(() -> service.customerFile(ACCESS, "file-1"), BriefingException.Code.NOT_FOUND);

        when(attachments.findByIdAndBriefingId("file-1", DRAFT_ID)).thenReturn(Optional.of(attachment));
        doThrow(new IOException("object missing")).when(storage).load("stored-1");
        assertFailure(() -> service.customerFile(ACCESS, "file-1"),
                BriefingException.Code.STORAGE_UNAVAILABLE);

        doReturn(jpeg()).when(storage).load("stored-1");
        when(retentions.findByContractingUnitId(UNIT)).thenReturn(Optional.empty(),
                Optional.of(disposedRetention(DRAFT_ID, UNIT)));
        assertFailure(() -> service.customerFile(ACCESS, "file-1"), BriefingException.Code.NOT_FOUND);

        when(retentions.findByContractingUnitId(UNIT)).thenReturn(Optional.empty());
        BriefingDraftService.StoredFile file = service.customerFile(ACCESS, "file-1");
        assertThat(file.bytes()).isEqualTo(jpeg());
        assertThat(file.contentType()).isEqualTo("image/jpeg");
        BriefingDraftService.StoredFile copy = new BriefingDraftService.StoredFile(jpeg(), "image/jpeg");
        assertThat(file).isEqualTo(copy).hasSameHashCodeAs(copy);
        assertThat(file.equals(file)).isTrue();
        assertThat(file.equals("image/jpeg")).isFalse();
        assertThat(file.toString()).contains("image/jpeg");

        when(drafts.findById("missing")).thenReturn(Optional.empty());
        assertFailure(() -> service.architectView(PRINCIPAL, "missing"), BriefingException.Code.NOT_FOUND);
        assertFailure(() -> service.architectFile(PRINCIPAL, "missing", "file-1"),
                BriefingException.Code.NOT_FOUND);

        assertFailure(() -> service.architectView(OTHER_PRINCIPAL, DRAFT_ID),
                BriefingException.Code.NOT_FOUND);
        assertFailure(() -> service.architectFile(OTHER_PRINCIPAL, DRAFT_ID, "file-1"),
                BriefingException.Code.NOT_FOUND);

        doThrow(new IOException("object missing")).when(storage).load("stored-1");
        assertFailure(() -> service.architectFile(PRINCIPAL, DRAFT_ID, "file-1"),
                BriefingException.Code.STORAGE_UNAVAILABLE);

        doReturn(jpeg()).when(storage).load("stored-1");
        assertThat(service.architectFile(PRINCIPAL, DRAFT_ID, "file-1").bytes()).isEqualTo(jpeg());
        assertThat(service.architectView(PRINCIPAL, DRAFT_ID).draft().status())
                .isEqualTo(BriefingDraft.AWAITING_REVIEW);

        when(drafts.findAwaitingReviewByArchitectId(ARCHITECT_ID))
                .thenReturn(List.of(awaitingDraft(), awaitingDraftOn(OTHER_UNIT, "briefing-2")));
        when(retentions.findByContractingUnitId(OTHER_UNIT)).thenReturn(Optional.of(
                disposedRetention("briefing-2", OTHER_UNIT)));
        when(attachments.countByBriefingIdAndKind(DRAFT_ID, "PHOTO")).thenReturn(2L);
        BriefingDraftService.QueueSnapshot queue = service.architectQueue(PRINCIPAL);
        assertThat(queue.waitingCount()).isEqualTo(1);
        assertThat(queue.items()).singleElement().satisfies(item -> {
            assertThat(item.briefingId()).isEqualTo(DRAFT_ID);
            assertThat(item.serviceName()).isEqualTo("Decor Interiores");
            assertThat(item.photoCount()).isEqualTo(2);
        });

        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.of(
                awaitingDraftWithContact("other-contact")));
        assertFailure(() -> service.state(ACCESS), BriefingException.Code.NOT_FOUND);

        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.of(editableDraft(Map.of())));
        assertThat(service.state(ACCESS).draft().status()).isEqualTo(BriefingDraft.DRAFT);
        assertThat(service.form(ACCESS).allQuestions()).isNotEmpty();

        when(drafts.findByContractingUnitId("unit-unknown")).thenReturn(Optional.empty());
        assertFailure(() -> service.form(UNKNOWN_ACCESS), BriefingException.Code.FORM_NOT_AVAILABLE);

        when(drafts.findByContractingUnitId("unit-unknown")).thenReturn(Optional.of(
                unknownServiceDraft()));
        assertFailure(() -> service.state(UNKNOWN_ACCESS), BriefingException.Code.FORM_NOT_AVAILABLE);
    }

    @Test
    void ensureDraftCreatesFreshDraftsAndRecoversFromTheDuplicateRace() {
        BriefingPageService.BriefingAccess createAccess = access("unit-create");
        when(drafts.findByContractingUnitId("unit-create")).thenReturn(Optional.empty());
        when(drafts.create(any())).thenAnswer(invocation -> invocation.getArgument(0));
        assertThat(service.state(createAccess).draft().status()).isEqualTo(BriefingDraft.DRAFT);
        verify(drafts).create(any());

        BriefingPageService.BriefingAccess raceAccess = access("unit-race");
        BriefingDraft existing = awaitingDraftOn("unit-race", "briefing-race");
        when(drafts.findByContractingUnitId("unit-race"))
                .thenReturn(Optional.empty(), Optional.of(existing));
        when(drafts.create(any())).thenThrow(new DuplicateKeyException("duplicate"));
        assertThat(service.state(raceAccess).draft().id()).isEqualTo("briefing-race");

        BriefingDraft foreign = new BriefingDraft("briefing-race", CHARGE_ID, "unit-race",
                CONVERSATION_ID, "other-contact", SERVICE_TYPE, "form-v1", ARCHITECT_ID, "Sala",
                dec(3), dec(4), null, null, Map.of(), BriefingDraft.DRAFT, null, null, null,
                List.of(), List.of(), List.of(), 0, NOW, NOW, 0);
        when(drafts.findByContractingUnitId("unit-race"))
                .thenReturn(Optional.empty(), Optional.of(foreign));
        assertFailure(() -> service.state(raceAccess), BriefingException.Code.NOT_FOUND);
    }

    // --------------------------------------------------------------- review

    @Test
    void reviewRejectsInvalidDecisionsAndNonAwaitingDrafts() {
        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.of(awaitingDraft()));

        assertFailure(() -> service.review(PRINCIPAL, DRAFT_ID, null, List.of()),
                BriefingException.Code.INVALID_REVIEW);
        assertFailure(() -> service.review(PRINCIPAL, DRAFT_ID, "MAYBE", List.of()),
                BriefingException.Code.INVALID_REVIEW);
        assertFailure(() -> service.review(PRINCIPAL, DRAFT_ID, "APPROVED", List.of("Foto")),
                BriefingException.Code.INVALID_REVIEW);
        assertFailure(() -> service.review(PRINCIPAL, DRAFT_ID, "CHANGES_REQUESTED", null),
                BriefingException.Code.INVALID_REVIEW);
        assertFailure(() -> service.review(PRINCIPAL, DRAFT_ID, "CHANGES_REQUESTED", List.of("  ")),
                BriefingException.Code.INVALID_REVIEW);
        assertFailure(() -> service.review(PRINCIPAL, DRAFT_ID, "CHANGES_REQUESTED",
                List.of("x".repeat(201))), BriefingException.Code.INVALID_REVIEW);
        List<String> tooMany = new ArrayList<>();
        for (int index = 0; index < 21; index++) {
            tooMany.add("item-" + index);
        }
        assertFailure(() -> service.review(PRINCIPAL, DRAFT_ID, "CHANGES_REQUESTED", tooMany),
                BriefingException.Code.INVALID_REVIEW);
        assertFailure(() -> service.review(PRINCIPAL, DRAFT_ID, "APPROVED", List.of(),
                List.of("PHOTOS")), BriefingException.Code.INVALID_REVIEW);
        assertFailure(() -> service.review(PRINCIPAL, DRAFT_ID, "APPROVED", List.of(),
                List.of(), List.of("s5-q7")), BriefingException.Code.INVALID_REVIEW);
        assertFailure(() -> service.review(PRINCIPAL, DRAFT_ID, "CHANGES_REQUESTED", List.of("Foto"),
                List.of("NOT_A_FIELD")), BriefingException.Code.INVALID_REVIEW);
        assertFailure(() -> service.review(PRINCIPAL, DRAFT_ID, "CHANGES_REQUESTED", List.of("Foto"),
                List.of("FORM_ANSWERS")), BriefingException.Code.INVALID_REVIEW);
        assertFailure(() -> service.review(PRINCIPAL, DRAFT_ID, "CHANGES_REQUESTED", List.of("Foto"),
                List.of("FORM_ANSWERS"), List.of(" ")), BriefingException.Code.INVALID_REVIEW);
        assertFailure(() -> service.review(PRINCIPAL, DRAFT_ID, "CHANGES_REQUESTED", List.of("Foto"),
                List.of("FORM_ANSWERS"), List.of("s99-q1")), BriefingException.Code.INVALID_REVIEW);
        assertFailure(() -> service.review(PRINCIPAL, DRAFT_ID, "CHANGES_REQUESTED", List.of("Foto"),
                List.of("FORM_ANSWERS"), List.of("s5-q6")), BriefingException.Code.INVALID_REVIEW);
        assertFailure(() -> service.review(OTHER_PRINCIPAL, DRAFT_ID, "APPROVED", List.of()),
                BriefingException.Code.NOT_FOUND);

        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.of(editableDraft(Map.of())));
        assertFailure(() -> service.review(PRINCIPAL, DRAFT_ID, "APPROVED", List.of()),
                BriefingException.Code.REVIEW_NOT_PENDING);

        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.of(approvedDraft()));
        BriefingDraftService.ReviewResult duplicate = service.review(PRINCIPAL, DRAFT_ID, "APPROVED",
                List.of());
        assertThat(duplicate.duplicate()).isTrue();
        assertThat(duplicate.state().draft().status()).isEqualTo(BriefingDraft.APPROVED);
        assertFailure(() -> service.review(PRINCIPAL, DRAFT_ID, "CHANGES_REQUESTED", List.of("Foto")),
                BriefingException.Code.REVIEW_ALREADY_DECIDED);

        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.of(
                changesRequestedDraft(List.of("MEASUREMENTS"), List.of(), Map.of(), 2)));
        BriefingDraftService.ReviewResult repeated = service.review(PRINCIPAL, DRAFT_ID,
                "CHANGES_REQUESTED", List.of("Ajustar"), List.of("MEASUREMENTS"));
        assertThat(repeated.duplicate()).isTrue();
        assertFailure(() -> service.review(PRINCIPAL, DRAFT_ID, "CHANGES_REQUESTED",
                List.of("Outro item"), List.of("MEASUREMENTS")),
                BriefingException.Code.REVIEW_ALREADY_DECIDED);

        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.of(awaitingDraft()));
        BriefingDraft approved = approvedDraft();
        when(drafts.recordReview(eq(DRAFT_ID), eq("APPROVED"), eq(ARCHITECT_ID), any(), any(), any(),
                any())).thenReturn(Optional.of(approved));
        BriefingDraftService.ReviewResult normalized = service.review(PRINCIPAL, DRAFT_ID,
                " approved ", List.of());
        assertThat(normalized.duplicate()).isFalse();
        assertThat(normalized.state().draft().status()).isEqualTo(BriefingDraft.APPROVED);

        BriefingDraft changes = changesRequestedDraft(List.of("FORM_ANSWERS"), List.of("s5-q7"),
                Map.of(), 2);
        when(drafts.recordReview(eq(DRAFT_ID), eq("CHANGES_REQUESTED"), eq(ARCHITECT_ID),
                eq(List.of("Ajustar")), eq(List.of("FORM_ANSWERS")), eq(List.of("s5-q7")), any()))
                .thenReturn(Optional.of(changes));
        BriefingDraftService.ReviewResult released = service.review(PRINCIPAL, DRAFT_ID,
                "CHANGES_REQUESTED", List.of("Ajustar"), List.of(), List.of("s5-q7"));
        assertThat(released.state().draft().status()).isEqualTo(BriefingDraft.CHANGES_REQUESTED);
        assertThat(released.state().draft().correctionQuestionIds()).containsExactly("s5-q7");
    }

    @Test
    void reviewHandlesConcurrentDecisionsAndOptionalNotifierFailures() {
        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.of(awaitingDraft()), Optional.of(approvedDraft()));
        when(drafts.recordReview(eq(DRAFT_ID), eq("APPROVED"), eq(ARCHITECT_ID), any(), any(), any(), any()))
                .thenReturn(Optional.empty());
        BriefingDraftService.ReviewResult duplicate = service.review(PRINCIPAL, DRAFT_ID, "APPROVED",
                List.of());
        assertThat(duplicate.duplicate()).isTrue();

        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.of(awaitingDraft()),
                Optional.of(editableDraft(Map.of())));
        assertFailure(() -> service.review(PRINCIPAL, DRAFT_ID, "APPROVED", List.of()),
                BriefingException.Code.REVIEW_NOT_PENDING);

        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.of(awaitingDraft()),
                Optional.of(changesRequestedDraft(List.of("MEASUREMENTS"), List.of(), Map.of(), 2)));
        assertFailure(() -> service.review(PRINCIPAL, DRAFT_ID, "CHANGES_REQUESTED", List.of("Foto")),
                BriefingException.Code.REVIEW_ALREADY_DECIDED);

        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.of(awaitingDraft()), Optional.empty());
        assertFailure(() -> service.review(PRINCIPAL, DRAFT_ID, "APPROVED", List.of()),
                BriefingException.Code.NOT_FOUND);

        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.of(awaitingDraft()),
                Optional.of(awaitingDraft()));
        assertFailure(() -> service.review(PRINCIPAL, DRAFT_ID, "APPROVED", List.of()),
                BriefingException.Code.REVIEW_ALREADY_DECIDED);

        BriefingDraftService notifying = newService(Optional.of(reviewNotifier),
                Optional.of(correctionNotifier));
        BriefingDraft editable = editableDraft(requiredAnswers());
        when(drafts.findByContractingUnitId(UNIT)).thenReturn(Optional.of(editable));
        when(attachments.findByBriefingId(DRAFT_ID)).thenReturn(List.of(photoAttachment("s5-q7", 0)));
        when(drafts.submitForReview(eq(DRAFT_ID), eq(0L), any()))
                .thenReturn(Optional.of(awaitingDraft()));

        notifying.submit(ACCESS);
        ArgumentCaptor<BriefingReviewNotice> notice = ArgumentCaptor.forClass(BriefingReviewNotice.class);
        verify(reviewNotifier).notifySubmitted(notice.capture());
        assertThat(notice.getValue().briefingId()).isEqualTo(DRAFT_ID);
        assertThat(notice.getValue().serviceName()).isEqualTo("Decor Interiores");
        assertThat(notice.getValue().submittedAt()).isEqualTo(NOW.minusSeconds(30));

        doThrow(new IllegalStateException("mail down")).when(reviewNotifier).notifySubmitted(any());
        assertThat(notifying.submit(ACCESS).draft().status()).isEqualTo(BriefingDraft.AWAITING_REVIEW);

        BriefingDraft changes = changesRequestedDraft(List.of("MEASUREMENTS"), List.of(), Map.of(), 2);
        when(drafts.findById(DRAFT_ID)).thenReturn(Optional.of(awaitingDraft()));
        when(drafts.recordReview(eq(DRAFT_ID), eq("CHANGES_REQUESTED"), eq(ARCHITECT_ID), any(), any(),
                any(), any())).thenReturn(Optional.of(changes));
        notifying.setOperationalNotices(operationalNotices);

        BriefingDraftService.ReviewResult decided = notifying.review(PRINCIPAL, DRAFT_ID,
                "CHANGES_REQUESTED", List.of("Ajustar"), List.of("MEASUREMENTS"));
        assertThat(decided.state().draft().status()).isEqualTo(BriefingDraft.CHANGES_REQUESTED);
        verify(operationalNotices).correctionRequested(changes);
        ArgumentCaptor<BriefingCorrectionNotice> correction =
                ArgumentCaptor.forClass(BriefingCorrectionNotice.class);
        verify(correctionNotifier).notifyCorrectionRequested(correction.capture());
        assertThat(correction.getValue().briefingId()).isEqualTo(DRAFT_ID);
        assertThat(correction.getValue().correctionFields()).containsExactly("MEASUREMENTS");

        doThrow(new IllegalStateException("notice down"))
                .when(operationalNotices).correctionRequested(any());
        doThrow(new IllegalStateException("template down"))
                .when(correctionNotifier).notifyCorrectionRequested(any());
        BriefingDraftService.ReviewResult resilient = notifying.review(PRINCIPAL, DRAFT_ID,
                "CHANGES_REQUESTED", List.of("Ajustar"), List.of("MEASUREMENTS"));
        assertThat(resilient.state().draft().status()).isEqualTo(BriefingDraft.CHANGES_REQUESTED);
    }

    // -------------------------------------------------------------- helpers

    private BriefingDraftService newService(Optional<BriefingReviewNotifier> notifier,
                                            Optional<BriefingCorrectionNotifier> corrections) {
        return new BriefingDraftService(drafts, attachments, retentions, storage, catalog, forms,
                properties, notifier, corrections, Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private static BriefingDraftService.DraftContent content(String environment, Number width,
                                                             Number length) {
        return new BriefingDraftService.DraftContent(environment, dec(width), dec(length), null, null);
    }

    private static BigDecimal dec(Number value) {
        return new BigDecimal(value.toString());
    }

    private static BriefingDraft editableDraft(Map<String, List<String>> answers) {
        return editableDraft(answers, dec(3), dec(4));
    }

    private static BriefingDraft editableDraft(Map<String, List<String>> answers, BigDecimal width,
                                               BigDecimal length) {
        return new BriefingDraft(DRAFT_ID, CHARGE_ID, UNIT, CONVERSATION_ID, CONTACT_ID, SERVICE_TYPE,
                "form-v1", ARCHITECT_ID, "Sala", width, length, null, null, answers,
                BriefingDraft.DRAFT, null, null, null, List.of(), List.of(), List.of(), 0,
                NOW.minusSeconds(600), NOW.minusSeconds(60), 0);
    }

    private static BriefingPageService.BriefingAccess access(String unit) {
        return new BriefingPageService.BriefingAccess(true, true, false, "scope", CHARGE_ID, "item-1",
                unit, SERVICE_TYPE, "Sala", CONVERSATION_ID, CONTACT_ID, "terms-1", NOW);
    }

    private static BriefingDraft awaitingDraftWithContact(String contactId) {
        return new BriefingDraft(DRAFT_ID, CHARGE_ID, UNIT, CONVERSATION_ID, contactId, SERVICE_TYPE,
                "form-v1", ARCHITECT_ID, "Sala", dec(3), dec(4), null, null, Map.of(),
                BriefingDraft.AWAITING_REVIEW, NOW.minusSeconds(30), null, null, List.of(), List.of(),
                List.of(), 1, NOW.minusSeconds(600), NOW.minusSeconds(30), 1);
    }

    private static BriefingDraft awaitingDraft() {
        return awaitingDraftOn(UNIT, DRAFT_ID);
    }

    private static BriefingDraft awaitingDraftOn(String unit, String id) {
        return new BriefingDraft(id, CHARGE_ID, unit, CONVERSATION_ID, CONTACT_ID, SERVICE_TYPE,
                "form-v1", ARCHITECT_ID, "Sala", dec(3), dec(4), null, null, Map.of(),
                BriefingDraft.AWAITING_REVIEW, NOW.minusSeconds(30), null, null, List.of(), List.of(),
                List.of(), 1, NOW.minusSeconds(600), NOW.minusSeconds(30), 1);
    }

    private static BriefingDraft approvedDraft() {
        return new BriefingDraft(DRAFT_ID, CHARGE_ID, UNIT, CONVERSATION_ID, CONTACT_ID, SERVICE_TYPE,
                "form-v1", ARCHITECT_ID, "Sala", dec(3), dec(4), null, null, Map.of(),
                BriefingDraft.APPROVED, NOW.minusSeconds(120), NOW.minusSeconds(60), ARCHITECT_ID,
                List.of(), List.of(), List.of(), 1, NOW.minusSeconds(600), NOW.minusSeconds(60), 1);
    }

    private static BriefingDraft changesRequestedDraft(List<String> fields, List<String> questionIds,
                                                       Map<String, List<String>> answers, long version) {
        return new BriefingDraft(DRAFT_ID, CHARGE_ID, UNIT, CONVERSATION_ID, CONTACT_ID, SERVICE_TYPE,
                "form-v1", ARCHITECT_ID, "Sala", dec(3), dec(4), null, null, answers,
                BriefingDraft.CHANGES_REQUESTED, NOW.minusSeconds(120), NOW.minusSeconds(60),
                ARCHITECT_ID, List.of("Ajustar"), fields, questionIds, 1, NOW.minusSeconds(600),
                NOW.minusSeconds(60), version);
    }

    private static BriefingDraft unknownServiceDraft() {
        return new BriefingDraft("briefing-unknown", CHARGE_ID, "unit-unknown", CONVERSATION_ID,
                CONTACT_ID, "UNKNOWN", "form-v1", ARCHITECT_ID, "Sala", dec(3), dec(4), null, null,
                Map.of(), BriefingDraft.DRAFT, null, null, null, List.of(), List.of(), List.of(), 0,
                NOW.minusSeconds(600), NOW.minusSeconds(60), 0);
    }

    private static BriefingRetention disposedRetention(String briefingId, String unit) {
        return new BriefingRetention("retention-" + briefingId, briefingId, CHARGE_ID, unit,
                BriefingRetention.DISPOSING, BriefingRetention.BASIS_NONE, null, null, null, null,
                BriefingRetention.Cancellation.none(), BriefingRetention.Hold.none(),
                BriefingRetention.Disposal.started("ops", NOW, "support ended"), NOW, NOW, 1);
    }

    private static BriefingAttachment photoAttachment(String questionId, long version) {
        return new BriefingAttachment("file-1", DRAFT_ID, BriefingAttachmentKind.PHOTO, "stored-1",
                "image/jpeg", jpeg().length, NOW, version, questionId, List.of());
    }

    private static Map<String, List<String>> requiredAnswers() {
        return BriefingFormFixtures.requiredAnswers(SERVICE_TYPE);
    }

    private static byte[] jpeg() {
        return new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0,
                'j', 'p', 'e', 'g', 'd', 'a', 't', 'a'};
    }

    private static byte[] oversizedJpeg() {
        byte[] bytes = new byte[17];
        bytes[0] = (byte) 0xFF;
        bytes[1] = (byte) 0xD8;
        bytes[2] = (byte) 0xFF;
        return bytes;
    }

    private static byte[] mp4() {
        return new byte[]{0, 0, 0, 0x18, 'f', 't', 'y', 'p', 'm', 'p', '4', '2'};
    }

    private static byte[] mov() {
        return new byte[]{0, 0, 0, 0x14, 'f', 't', 'y', 'p', 'q', 't', ' ', ' '};
    }

    private static byte[] png() {
        return new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0};
    }

    private static byte[] webp() {
        return new byte[]{'R', 'I', 'F', 'F', 0, 0, 0, 0, 'W', 'E', 'B', 'P'};
    }

    private static byte[] webm() {
        return new byte[]{0x1A, 0x45, (byte) 0xDF, (byte) 0xA3, 0, 0, 0, 0, 0, 0, 0, 0};
    }

    private static byte[] pdf() {
        return "%PDF-1.4".getBytes(StandardCharsets.US_ASCII);
    }

    private static void assertFailure(ThrowingCallable call, BriefingException.Code code) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BriefingException.class,
                failure -> assertThat(failure.code()).isEqualTo(code));
    }

    private static void assertFailureWithMessage(ThrowingCallable call, BriefingException.Code code,
                                                 String message) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BriefingException.class, failure -> {
            assertThat(failure.code()).isEqualTo(code);
            assertThat(failure.getMessage()).contains(message);
        });
    }

    private static void assertIncomplete(ThrowingCallable call, String expectedDetail) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BriefingException.class, failure -> {
            assertThat(failure.code()).isEqualTo(BriefingException.Code.BRIEFING_INCOMPLETE);
            assertThat(failure.details()).contains(expectedDetail);
        });
    }

    private static void assertFailureDetails(ThrowingCallable call, BriefingException.Code code,
                                             List<String> details) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BriefingException.class, failure -> {
            assertThat(failure.code()).isEqualTo(code);
            assertThat(failure.details()).containsExactlyElementsOf(details);
        });
    }
}
