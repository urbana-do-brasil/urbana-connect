package br.com.urbana.connect.domain.scheduling.model;

/**
 * Result of one outbound attempt. {@code accepted} means the transport took
 * responsibility for the message; it never means the customer booked a slot.
 */
public record SchedulingDeliveryReceipt(boolean accepted, String failureCode) {

    public SchedulingDeliveryReceipt {
        if (accepted && failureCode != null && !failureCode.isBlank()) {
            throw new IllegalArgumentException("an accepted delivery cannot carry a failure code");
        }
        if (!accepted && (failureCode == null || failureCode.isBlank())) {
            throw new IllegalArgumentException("a rejected delivery requires a failure code");
        }
    }

    public static SchedulingDeliveryReceipt delivered() {
        return new SchedulingDeliveryReceipt(true, null);
    }

    public static SchedulingDeliveryReceipt rejected(String failureCode) {
        return new SchedulingDeliveryReceipt(false, failureCode);
    }
}
