package br.com.urbana.connect.application.operator;

import br.com.urbana.connect.domain.reception.model.HumanHandoffNotification;
import br.com.urbana.connect.domain.reception.port.out.HumanHandoffNotificationGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Persists the handoff outbox record exactly once and, only on the first
 * insertion, sends an internal e-mail that does not include customer content.
 */
public final class NotifyingHumanHandoffGateway implements HumanHandoffNotificationGateway {
    private static final Logger LOGGER = LoggerFactory.getLogger(NotifyingHumanHandoffGateway.class);
    private final HumanHandoffNotificationGateway store;
    private final OperatorEmailGateway email;
    private final String panelBaseUrl;
    private final Set<String> claimedInProcess = ConcurrentHashMap.newKeySet();

    public NotifyingHumanHandoffGateway(HumanHandoffNotificationGateway store,
                                        OperatorEmailGateway email,
                                        String panelBaseUrl) {
        this.store = store;
        this.email = email;
        this.panelBaseUrl = panelBaseUrl;
    }

    @Override
    public boolean notifyIfAbsent(HumanHandoffNotification notification) {
        boolean inserted;
        if (store == null) {
            inserted = claimedInProcess.add(notification.idempotencyKey());
        } else {
            inserted = store.notifyIfAbsent(notification);
        }
        if (!inserted) {
            return false;
        }
        if (email != null) {
            try {
                email.send(toEmail(notification));
            } catch (RuntimeException failure) {
                // The handoff and its durable outbox record stay valid even
                // when SMTP is unavailable. Retrying later could duplicate
                // the notice, so fail closed and leave an operational log.
                LOGGER.warn("Internal handoff notification not delivered: {}", notification.notificationId(), failure);
            }
        }
        return true;
    }

    private OperatorEmail toEmail(HumanHandoffNotification notification) {
        int pendingFields = notification.missingIcpFields().size();
        String body = """
                Uma conversa entrou na fila de atendimento humano.

                Serviço: %s
                Etapa: %s
                Pagamento: %s
                Campos de perfil pendentes: %d

                Abrir o painel: %s

                Este aviso não contém dados do cliente, histórico ou anexos.
                """.formatted(
                valueOrNone(notification.serviceType()),
                valueOrNone(notification.commercialStage()),
                valueOrNone(notification.paymentStatus()),
                pendingFields,
                panelUrl());
        return new OperatorEmail("Urbana Connect — atendimento humano aguardando", body);
    }

    private String panelUrl() {
        if (panelBaseUrl == null || panelBaseUrl.isBlank()) {
            return "/painel";
        }
        String base = panelBaseUrl.trim();
        return (base.endsWith("/") ? base.substring(0, base.length() - 1) : base) + "/painel";
    }

    private static String valueOrNone(String value) {
        return value == null || value.isBlank() ? "não informado" : value;
    }
}
