package br.com.urbana.connect.application.funds;

import br.com.urbana.connect.domain.funds.model.AiFundsAlert;
import br.com.urbana.connect.domain.funds.model.AiFundsAlertType;
import br.com.urbana.connect.domain.funds.port.out.AiFundsAlertStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Claims one durable alert row before sending, mirroring the existing human
 * handoff outbox. A duplicate claim never sends a second e-mail.
 */
public final class NotifyingAiFundsAlertGateway implements AiFundsAlertNotifier {
    private static final Logger LOGGER = LoggerFactory.getLogger(NotifyingAiFundsAlertGateway.class);

    private final AiFundsAlertStore store;
    private final AiFundsAlertEmailGateway email;
    private final List<String> recipients;

    public NotifyingAiFundsAlertGateway(AiFundsAlertStore store, AiFundsAlertEmailGateway email,
                                        List<String> recipients) {
        this.store = Objects.requireNonNull(store, "store");
        this.email = email;
        this.recipients = recipients == null ? List.of() : recipients.stream()
                .filter(value -> value != null && !value.isBlank())
                .map(String::trim)
                .toList();
        if (this.recipients.isEmpty()) {
            throw new IllegalStateException(
                    "urbana.ai-funds.alert-recipients must be configured when monitoring is enabled");
        }
    }

    @Override
    public boolean notifyIfAbsent(AiFundsAlert alert) {
        Objects.requireNonNull(alert, "alert");
        if (!store.insertIfAbsent(alert)) {
            return false;
        }
        if (email != null) {
            try {
                email.send(toEmail(alert));
            } catch (RuntimeException failure) {
                // The durable alert remains claimed. Retrying could duplicate
                // the notice, so fail closed and leave an operational log.
                LOGGER.warn("AI funds alert e-mail not delivered type={} failure={}",
                        alert.type(), failure.getClass().getSimpleName());
            }
        }
        return true;
    }

    private AiFundsAlertEmail toEmail(AiFundsAlert alert) {
        String subject = alert.type() == AiFundsAlertType.EXHAUSTED
                ? "Urbana Connect — saldo OpenRouter esgotado"
                : "Urbana Connect — saldo OpenRouter baixo";
        String heading = alert.type() == AiFundsAlertType.EXHAUSTED
                ? "O saldo de créditos da Urba na OpenRouter está esgotado."
                : "O saldo de créditos da Urba na OpenRouter está baixo.";
        String consequence = alert.type() == AiFundsAlertType.EXHAUSTED
                ? "A Urba interrompeu chamadas pagas e encaminhou as conversas afetadas para atendimento humano. "
                + "Nenhuma resposta automática foi enviada ao cliente."
                : "Se o saldo chegar a zero, a Urba interromperá chamadas pagas e encaminhará as conversas "
                + "afetadas para atendimento humano sem resposta automática ao cliente.";
        String body = """
                %s

                Saldo restante: US$ %s
                Consumo observado no mês (UTC): US$ %s
                Ciclo de recarga: %d
                Observado em: %s

                A recarga manual é exclusiva do responsável ou da CEO. Nenhuma compra ou recarga automática
                foi executada. Este aviso não contém dados de clientes nem credenciais.
                """.formatted(heading, formatUsd(alert.remainingUsd()), formatUsd(alert.monthlyUsageUsd()),
                alert.cycle(), alert.observedAt());
        return new AiFundsAlertEmail(recipients, subject, body + consequence);
    }

    private static String formatUsd(BigDecimal value) {
        return String.format(Locale.ROOT, "%.2f", value);
    }
}
