package br.com.urbana.connect.application.operator;

import br.com.urbana.connect.domain.reception.port.out.HermesResumeGateway;

import java.util.Objects;
import java.util.function.BooleanSupplier;

/**
 * Suppresses a provider-generated proactive message when the WhatsApp
 * customer-service window is closed. The resume still completes and ownership
 * still returns to Urba; no outbound transcript record is fabricated.
 */
public final class WindowGuardedResumeGateway implements HermesResumeGateway {
    private final HermesResumeGateway delegate;
    private final BooleanSupplier windowOpen;

    public WindowGuardedResumeGateway(HermesResumeGateway delegate, BooleanSupplier windowOpen) {
        this.delegate = Objects.requireNonNull(delegate, "delegate");
        this.windowOpen = Objects.requireNonNull(windowOpen, "windowOpen");
    }

    @Override
    public ContextSyncReceipt synchronize(String sessionId, ResumeContext context) {
        return delegate.synchronize(sessionId, context);
    }

    @Override
    public ResumeDecision decide(String sessionId, ResumeCommand command) {
        ResumeDecision decision = delegate.decide(sessionId, command);
        if (decision == null || decision.action() != Action.SEND_MESSAGE || windowOpen.getAsBoolean()) {
            return decision;
        }
        return new ResumeDecision(decision.resumeId(), decision.effectiveSessionId(), Action.WAIT,
                "NONE", null, decision.evidenceMessageIds(), "WHATSAPP_WINDOW_CLOSED",
                decision.confidence());
    }
}
