package br.com.urbana.connect.domain.reception.model;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalInt;

/**
 * One durable open order for a conversation. It keeps the numbered, priced
 * composition that the customer is reviewing; it is deliberately separate from
 * the charge so a revision can invalidate every acceptance before the provider
 * is asked for a replacement charge.
 */
public record ContractingOrder(
        String id,
        String conversationId,
        String contactId,
        List<ContractingOrderItem> items,
        long revision,
        long version,
        List<ContractingOrderRevision> history,
        Instant createdAt,
        Instant updatedAt) {

    public ContractingOrder {
        id = require(id, "id");
        conversationId = require(conversationId, "conversationId");
        contactId = require(contactId, "contactId");
        items = List.copyOf(Objects.requireNonNull(items, "items"));
        history = List.copyOf(Objects.requireNonNull(history, "history"));
        if (revision < 0) {
            throw new IllegalArgumentException("revision must be non-negative");
        }
        if (version < 0) {
            throw new IllegalArgumentException("version must be non-negative");
        }
        long distinctUnits = items.stream().map(ContractingOrderItem::contractingUnitId).distinct().count();
        if (distinctUnits != items.size()) {
            throw new IllegalArgumentException("an environment can appear only once in the order");
        }
        createdAt = Objects.requireNonNull(createdAt, "createdAt");
        updatedAt = Objects.requireNonNull(updatedAt, "updatedAt");
    }

    public static ContractingOrder open(String id, String conversationId, String contactId,
                                        Instant now) {
        return new ContractingOrder(id, conversationId, contactId, List.of(), 0, 0, List.of(),
                Objects.requireNonNull(now, "now"), now);
    }

    public boolean empty() {
        return items.isEmpty();
    }

    public ContractingOrder addItem(String itemId, String serviceType, String serviceName,
                                    String environmentLabel, String environmentSourceMessageId,
                                    String contractingUnitId, BigDecimal amount, Instant now) {
        if (items.stream().anyMatch(item -> item.contractingUnitId().equals(contractingUnitId))) {
            throw new IllegalArgumentException("this service/environment pair is already in the order");
        }
        List<ContractingOrderItem> next = new ArrayList<>();
        items.forEach(item -> next.add(item.invalidate(now)));
        next.add(new ContractingOrderItem(itemId, serviceType, serviceName, environmentLabel,
                environmentSourceMessageId, contractingUnitId, amount.setScale(2, RoundingMode.HALF_UP),
                now, now, now, null, null, null));
        return revise("ITEM_ADDED", next, now);
    }

    public ContractingOrder changeItem(int itemNumber, String serviceType, String serviceName,
                                       String environmentLabel, String environmentSourceMessageId,
                                       String contractingUnitId, BigDecimal amount, Instant now) {
        int index = indexOf(itemNumber);
        if (items.stream().filter(item -> !item.itemId().equals(items.get(index).itemId()))
                .anyMatch(item -> item.contractingUnitId().equals(contractingUnitId))) {
            throw new IllegalArgumentException("this service/environment pair is already in the order");
        }
        List<ContractingOrderItem> next = new ArrayList<>(items);
        ContractingOrderItem changed = items.get(index).withComposition(serviceType, serviceName,
                environmentLabel, environmentSourceMessageId, contractingUnitId,
                amount.setScale(2, RoundingMode.HALF_UP), now);
        for (int position = 0; position < next.size(); position++) {
            next.set(position, next.get(position).invalidate(now));
        }
        next.set(index, changed);
        return revise("ITEM_CHANGED", next, now);
    }

    public ContractingOrder removeItem(int itemNumber, Instant now) {
        int index = indexOf(itemNumber);
        List<ContractingOrderItem> next = new ArrayList<>(items);
        next.remove(index);
        for (int position = 0; position < next.size(); position++) {
            next.set(position, next.get(position).invalidate(now));
        }
        return revise("ITEM_REMOVED", next, now);
    }

    /**
     * Applies current catalog prices. Any difference invalidates every
     * acceptance, because both the disclosed amount and the total changed.
     */
    public ContractingOrder reprice(Map<String, BigDecimal> pricesByServiceType, Instant now) {
        Map<String, BigDecimal> prices = pricesByServiceType == null ? Map.of() : pricesByServiceType;
        boolean changed = items.stream().anyMatch(item -> {
            BigDecimal price = prices.get(item.serviceType());
            return price != null && item.amount().compareTo(price.setScale(2, RoundingMode.HALF_UP)) != 0;
        });
        if (!changed) {
            return this;
        }
        List<ContractingOrderItem> next = new ArrayList<>();
        for (ContractingOrderItem item : items) {
            BigDecimal current = prices.getOrDefault(item.serviceType(), item.amount());
            ContractingOrderItem repriced = item.reprice(current, now);
            next.add(repriced.accepted() ? repriced.invalidate(now) : repriced);
        }
        return revise("PRICE_REFRESHED", next, now);
    }

    public ContractingOrder accept(int itemNumber, String presentationId, String termsResource,
                                   Instant acceptedAt, Instant now) {
        return acceptAll(List.of(new Acceptance(itemNumber, presentationId, termsResource, acceptedAt)),
                now);
    }

    public ContractingOrder refreshTerms(Map<String, String> resources, Instant now) {
        List<ContractingOrderItem> next = items.stream()
                .map(item -> item.accepted() && !item.termsResource().equals(resources.get(item.serviceType()))
                        ? item.invalidate(now) : item)
                .toList();
        return next.equals(items) ? this : revise("TERMS_REFRESHED", next, now);
    }

    public ContractingOrder acceptAll(List<Acceptance> acceptances, Instant now) {
        if (acceptances == null || acceptances.isEmpty()) {
            return this;
        }
        List<ContractingOrderItem> next = new ArrayList<>(items);
        for (Acceptance acceptance : acceptances) {
            int index = indexOf(acceptance.itemNumber());
            next.set(index, items.get(index).accept(acceptance.presentationId(),
                    acceptance.termsResource(), acceptance.acceptedAt(), now));
        }
        return new ContractingOrder(id, conversationId, contactId, next, revision, version + 1,
                history, createdAt, now);
    }

    public record Acceptance(int itemNumber, String presentationId, String termsResource,
                             Instant acceptedAt) {
        public Acceptance {
            if (itemNumber < 1) {
                throw new IllegalArgumentException("itemNumber must be positive");
            }
            if (presentationId == null || presentationId.isBlank()) {
                throw new IllegalArgumentException("presentationId must not be blank");
            }
            if (termsResource == null || termsResource.isBlank()) {
                throw new IllegalArgumentException("termsResource must not be blank");
            }
            Objects.requireNonNull(acceptedAt, "acceptedAt");
        }
    }

    public int number(ContractingOrderItem item) {
        int index = items.indexOf(item);
        if (index < 0) {
            throw new IllegalArgumentException("item does not belong to the order");
        }
        return index + 1;
    }

    public OptionalInt nextAcceptanceNumber() {
        for (int index = 0; index < items.size(); index++) {
            if (!items.get(index).accepted()) {
                return OptionalInt.of(index + 1);
            }
        }
        return OptionalInt.empty();
    }

    public boolean allAccepted() {
        return !items.isEmpty() && items.stream().allMatch(ContractingOrderItem::accepted);
    }

    public BigDecimal total() {
        return items.stream().map(ContractingOrderItem::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .setScale(2, RoundingMode.HALF_UP);
    }

    /** Numbered disclosure used in the conversation and in the provider charge. */
    public String summary() {
        if (items.isEmpty()) {
            return "Nenhum item no pedido. Total: R$ 0,00";
        }
        StringBuilder summary = new StringBuilder();
        for (int index = 0; index < items.size(); index++) {
            ContractingOrderItem item = items.get(index);
            if (index > 0) {
                summary.append('\n');
            }
            summary.append(index + 1).append(". ").append(item.serviceName())
                    .append(" — ").append(item.environmentLabel())
                    .append(" — R$ ").append(format(item.amount()));
        }
        List<BigDecimal> facadePrices = items.stream()
                .filter(item -> "DECOR_FACHADA".equals(item.serviceType()))
                .map(ContractingOrderItem::amount).toList();
        if (!facadePrices.isEmpty() && facadePrices.stream().distinct().count() == 1) {
            BigDecimal price = facadePrices.getFirst();
            summary.append("\nDecor Fachada: ").append(facadePrices.size()).append(" × R$ ")
                    .append(format(price)).append(" = R$ ")
                    .append(format(price.multiply(BigDecimal.valueOf(facadePrices.size()))));
        }
        summary.append("\nTotal: R$ ").append(format(total()));
        return summary.toString();
    }

    public Map<String, String> presentationIdsByUnit() {
        Map<String, String> values = new LinkedHashMap<>();
        items.forEach(item -> values.put(item.contractingUnitId(), item.termsPresentationId()));
        return values;
    }

    private ContractingOrder revise(String changeType, List<ContractingOrderItem> nextItems,
                                    Instant now) {
        long nextRevision = revision + 1;
        ContractingOrder revised = new ContractingOrder(id, conversationId, contactId, nextItems,
                nextRevision, version + 1, history, createdAt, now);
        List<ContractingOrderRevision> nextHistory = new ArrayList<>(history);
        nextHistory.add(new ContractingOrderRevision(nextRevision, changeType, revised.summary(),
                revised.total(), now));
        return new ContractingOrder(id, conversationId, contactId, nextItems, nextRevision,
                revised.version(), nextHistory, createdAt, now);
    }

    private int indexOf(int itemNumber) {
        if (itemNumber < 1 || itemNumber > items.size()) {
            throw new IllegalArgumentException("order item number is not present: " + itemNumber);
        }
        return itemNumber - 1;
    }

    private static String format(BigDecimal amount) {
        return amount.setScale(2, RoundingMode.HALF_UP).toPlainString().replace('.', ',');
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value;
    }
}
