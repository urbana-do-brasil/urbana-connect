package br.com.urbana.connect.application.funds;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.math.BigDecimal;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/**
 * Default-off OpenRouter account monitoring. Enabling it requires a dedicated
 * management key only for the read-only credits endpoint; no inference key or
 * purchase permission is part of this contract.
 */
@ConfigurationProperties(prefix = "urbana.ai-funds")
public class AiFundsProperties {
    private boolean enabled;
    private String transport = "http";
    private String baseUrl = "https://openrouter.ai/api/v1";
    private String managementApiKey = "";
    private BigDecimal lowBalanceUsd = new BigDecimal("1.00");
    private long pollIntervalMs = 300_000L;
    private long initialDelayMs = 30_000L;
    private boolean schedulerEnabled = true;
    private Duration timeout = Duration.ofSeconds(10);
    private List<String> alertRecipients = new ArrayList<>();

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getTransport() {
        return transport;
    }

    public void setTransport(String transport) {
        this.transport = transport;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getManagementApiKey() {
        return managementApiKey;
    }

    public void setManagementApiKey(String managementApiKey) {
        this.managementApiKey = managementApiKey;
    }

    public BigDecimal getLowBalanceUsd() {
        return lowBalanceUsd;
    }

    public void setLowBalanceUsd(BigDecimal lowBalanceUsd) {
        this.lowBalanceUsd = lowBalanceUsd;
    }

    public long getPollIntervalMs() {
        return pollIntervalMs;
    }

    public void setPollIntervalMs(long pollIntervalMs) {
        this.pollIntervalMs = pollIntervalMs;
    }

    public long getInitialDelayMs() {
        return initialDelayMs;
    }

    public void setInitialDelayMs(long initialDelayMs) {
        this.initialDelayMs = initialDelayMs;
    }

    public boolean isSchedulerEnabled() {
        return schedulerEnabled;
    }

    public void setSchedulerEnabled(boolean schedulerEnabled) {
        this.schedulerEnabled = schedulerEnabled;
    }

    public Duration getTimeout() {
        return timeout;
    }

    public void setTimeout(Duration timeout) {
        this.timeout = timeout;
    }

    public List<String> getAlertRecipients() {
        return alertRecipients;
    }

    public void setAlertRecipients(List<String> alertRecipients) {
        this.alertRecipients = alertRecipients == null ? new ArrayList<>() : alertRecipients;
    }
}
