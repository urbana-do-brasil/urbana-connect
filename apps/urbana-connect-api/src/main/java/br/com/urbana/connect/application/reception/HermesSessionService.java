package br.com.urbana.connect.application.reception;

import br.com.urbana.connect.domain.reception.model.AgentSessionLink;
import br.com.urbana.connect.domain.reception.port.out.AgentSessionLinkGateway;
import br.com.urbana.connect.domain.reception.port.out.HermesSessionsGateway;
import br.com.urbana.connect.infrastructure.hermes.HttpHermesSessionsGateway;

import java.time.Clock;
import java.time.Instant;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Resolves the persistent Hermes session without rebuilding normal history. */
public class HermesSessionService {
    private final HermesSessionsGateway sessions;
    private final AgentSessionLinkGateway links;
    private final Clock clock;

    public HermesSessionService(HermesSessionsGateway sessions, AgentSessionLinkGateway links) {
        this(sessions, links, Clock.systemUTC());
    }

    public HermesSessionService(HermesSessionsGateway sessions, AgentSessionLinkGateway links, Clock clock) {
        this.sessions = sessions;
        this.links = links;
        this.clock = clock;
    }

    public SessionResolution resolve(String contactId) {
        Instant now = clock.instant();
        return links.findActiveByContactId(contactId)
                .map(link -> {
                    try {
                        AgentSessionLink touched = links.touchActive(contactId, link.hermesSessionId(), now);
                        return new SessionResolution(touched.hermesSessionId(), false, false, touched);
                    } catch (IllegalStateException race) {
                        AgentSessionLink winner = links.findActiveByContactId(contactId)
                                .orElseThrow(() -> race);
                        return new SessionResolution(winner.hermesSessionId(), false, false, winner);
                    }
                })
                .orElseGet(() -> create(contactId, now, false));
    }

    public SessionResolution resolveOrCreate(String contactId) {
        return resolve(contactId);
    }

    public HermesSessionsGateway.HermesChatResult chat(String contactId, HermesSessionsGateway.HermesChatRequest request) {
        return chat(contactId, request, () -> true);
    }

    /**
     * Sends the turn to the persistent session. A missing Hermes session is
     * replaced once and receives the original turn once, but only while the
     * caller still permits automated dispatch. Failures before that dispatch
     * are reported as session unavailability, never as an ambiguous chat.
     */
    public HermesSessionsGateway.HermesChatResult chat(String contactId, HermesSessionsGateway.HermesChatRequest request,
                                                       BooleanSupplier recoveryDispatchAllowed) {
        return chat(contactId, request, recoveryDispatchAllowed, null);
    }

    public HermesSessionsGateway.HermesChatResult chat(String contactId, HermesSessionsGateway.HermesChatRequest request,
                                                       BooleanSupplier recoveryDispatchAllowed,
                                                       Consumer<String> onSessionReplacement) {
        SessionResolution resolution = resolve(contactId);
        try {
            HermesSessionsGateway.HermesChatResult result = sessions.chat(resolution.sessionId(), request);
            return reconcileRotation(contactId, resolution.link(), result);
        } catch (HttpHermesSessionsGateway.HermesSessionsException exception) {
            if (exception.status() != 404) {
                throw exception;
            }
            return recoverLostSession(contactId, resolution.link(), request,
                    recoveryDispatchAllowed, onSessionReplacement);
        }
    }

    public HermesSessionsGateway.HermesHistorySnapshot historySnapshot(String sessionId) {
        return sessions.historySnapshot(sessionId);
    }

    public SessionResolution recover(String contactId, String lostSessionId) {
        Instant now = clock.instant();
        // Create in Hermes before the CAS. A failed CAS leaves only an
        // orphaned Hermes session for later cleanup; it never leaves Mongo
        // without an ACTIVE contact mapping.
        String replacementSessionId = sessions.createSession(contactId);
        AgentSessionLink replacement = AgentSessionLink.active(contactId, replacementSessionId, now);
        try {
            AgentSessionLink saved = links.replaceActive(contactId, lostSessionId, replacement,
                    br.com.urbana.connect.domain.reception.model.SessionLinkStatus.LOST);
            return new SessionResolution(saved.hermesSessionId(), true, true, saved);
        } catch (IllegalStateException race) {
            AgentSessionLink winner = links.findActiveByContactId(contactId)
                    .orElseThrow(() -> new IllegalStateException("session recovery lost CAS and no active winner exists", race));
            return new SessionResolution(winner.hermesSessionId(), false, true, winner);
        }
    }

    private HermesSessionsGateway.HermesChatResult recoverLostSession(String contactId, AgentSessionLink previous,
                                                                        HermesSessionsGateway.HermesChatRequest request,
                                                                        BooleanSupplier recoveryDispatchAllowed,
                                                                        Consumer<String> onSessionReplacement) {
        if (recoveryDispatchAllowed != null && !recoveryDispatchAllowed.getAsBoolean()) {
            throw new SessionRecoveryException("session recovery blocked before replacement", null);
        }
        SessionResolution replacement;
        try {
            replacement = recover(contactId, previous.hermesSessionId());
        } catch (RuntimeException failure) {
            throw new SessionRecoveryException("session replacement could not be created", failure);
        }
        if (recoveryDispatchAllowed != null && !recoveryDispatchAllowed.getAsBoolean()) {
            throw new SessionRecoveryException("session recovery blocked before dispatch", null);
        }
        if (onSessionReplacement != null) {
            try {
                onSessionReplacement.accept(replacement.sessionId());
            } catch (RuntimeException failure) {
                throw new SessionRecoveryException("session recovery lease transfer failed", failure);
            }
        }
        String checkpoint = captureHistoryCheckpoint(replacement.sessionId());
        if (recoveryDispatchAllowed != null && !recoveryDispatchAllowed.getAsBoolean()) {
            throw new SessionRecoveryException("session recovery blocked before dispatch", null);
        }
        HermesSessionsGateway.HermesChatResult result;
        try {
            result = sessions.chat(replacement.sessionId(), request);
        } catch (RuntimeException failure) {
            if (failure instanceof HttpHermesSessionsGateway.HermesSessionsException hermesFailure
                    && hermesFailure.phase()
                    == HttpHermesSessionsGateway.HermesFailurePhase.PRE_DISPATCH) {
                throw new SessionRecoveryException("replacement chat rejected before dispatch", failure);
            }
            throw new RecoveredChatFailureException(replacement.sessionId(), checkpoint, failure);
        }
        return reconcileRotation(contactId, replacement.link(), result);
    }

    private String captureHistoryCheckpoint(String sessionId) {
        try {
            HermesSessionsGateway.HermesHistorySnapshot snapshot = sessions.historySnapshot(sessionId);
            return snapshot.stableCursor().map(cursor -> cursor + "|" + snapshot.messages().size()).orElse(null);
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    private HermesSessionsGateway.HermesChatResult reconcileRotation(String contactId, AgentSessionLink current,
                                                                      HermesSessionsGateway.HermesChatResult result) {
        Instant now = clock.instant();
        if (!result.effectiveSessionId().equals(current.hermesSessionId())) {
            AgentSessionLink replacement = AgentSessionLink.active(contactId, result.effectiveSessionId(), now);
            links.replaceActive(contactId, current.hermesSessionId(), replacement,
                    br.com.urbana.connect.domain.reception.model.SessionLinkStatus.REPLACED);
            return result;
        }
        links.touchActive(contactId, current.hermesSessionId(), now);
        return result;
    }

    private SessionResolution create(String contactId, Instant now, boolean recovered) {
        String sessionId = sessions.createSession(contactId);
        AgentSessionLink link = AgentSessionLink.active(contactId, sessionId, now);
        AgentSessionLink saved = links.createIfAbsent(link);
        return new SessionResolution(saved.hermesSessionId(), saved.hermesSessionId().equals(sessionId), recovered, saved);
    }

    /** No chat was dispatched; the turn may be safely guided or blocked. */
    public static final class SessionRecoveryException extends RuntimeException {
        public SessionRecoveryException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    /** The replacement chat may have been dispatched; its session/checkpoint are authoritative. */
    public static final class RecoveredChatFailureException extends RuntimeException {
        private final String sessionId;
        private final String historyCheckpoint;
        private final RuntimeException failure;

        public RecoveredChatFailureException(String sessionId, String historyCheckpoint, RuntimeException failure) {
            super("replacement chat failed after session recovery", failure);
            this.sessionId = sessionId;
            this.historyCheckpoint = historyCheckpoint;
            this.failure = failure;
        }

        public String sessionId() {
            return sessionId;
        }

        public String historyCheckpoint() {
            return historyCheckpoint;
        }

        public RuntimeException failure() {
            return failure;
        }
    }

    public record SessionResolution(String sessionId, boolean created, boolean recovered, AgentSessionLink link) {
        public SessionResolution {
            if (sessionId == null || sessionId.isBlank() || link == null) {
                throw new IllegalArgumentException("session resolution is incomplete");
            }
        }
    }
}
