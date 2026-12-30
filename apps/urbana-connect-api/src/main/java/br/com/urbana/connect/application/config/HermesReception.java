package br.com.urbana.connect.application.config;

/**
 * Shared property expressions for Hermes reception. The official channel and
 * the local simulator both run the reception stack, but only the simulator
 * switch enables simulator routes, workers, queues and fixtures. Fiscal review
 * follows reception plus Asaas, never the simulator flag alone.
 */
public final class HermesReception {
    public static final String ENABLED = "(${hermes.channel.enabled:false} || ${hermes.poc.enabled:false})";
    public static final String DISABLED = "!" + ENABLED;
    public static final String FISCAL = ENABLED + " && ${urbana.payments.asaas.enabled:false}";

    private HermesReception() {
    }
}
