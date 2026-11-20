package br.com.urbana.connect.application.briefing;

/**
 * Delivery boundary for the customer correction guidance. The production
 * WhatsApp template dispatcher belongs to the notice-dispatch ticket; this
 * slice only provides a simulated, non-customer-facing implementation so the
 * correction decision can be exercised without calling Meta or a paid
 * template.
 */
public interface BriefingCorrectionNotifier {
    void notifyCorrectionRequested(BriefingCorrectionNotice notice);
}
