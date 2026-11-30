package br.com.urbana.connect.application.funds;

import br.com.urbana.connect.domain.reception.model.ReceptionConversation;

/**
 * Silent human-queue reason used when paid inference is unavailable. A queued
 * conversation stays HUMAN after recharge until an explicit operator return.
 */
public final class AiFundsHandoff {
    public static final String REASON =
            "saldo de créditos de IA esgotado; aguardando atendimento humano";

    private AiFundsHandoff() {
    }

    public static boolean isQueued(ReceptionConversation conversation) {
        return conversation != null && conversation.isHuman()
                && REASON.equals(conversation.handoffReason());
    }
}
