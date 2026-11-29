package br.com.urbana.connect.domain.reception.model;

import java.util.Arrays;

public enum DomainToolName {
    GET_CUSTOMER_PROFILE("get_customer_profile"),
    UPDATE_CUSTOMER_FACT("update_customer_fact"),
    LIST_AVAILABLE_SERVICES("list_available_services"),
    PREPARE_TERMS("prepare_terms"),
    COLLECT_FISCAL_DATA("collect_fiscal_data"),
    OPEN_MINOR_CONSENT("open_minor_consent"),
    PREPARE_PAYMENT("prepare_payment"),
    GET_OPEN_ORDER("get_open_order"),
    ADD_ORDER_ITEM("add_order_item"),
    CHANGE_ORDER_ITEM("change_order_item"),
    REMOVE_ORDER_ITEM("remove_order_item"),
    PREPARE_ORDER_PAYMENT("prepare_order_payment"),
    REQUEST_HUMAN_HANDOFF("request_human_handoff");

    private final String wireName;

    DomainToolName(String wireName) {
        this.wireName = wireName;
    }

    public String wireName() {
        return wireName;
    }

    public static DomainToolName fromWireName(String name) {
        return Arrays.stream(values()).filter(v -> v.wireName.equals(name)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("tool is not allowlisted: " + name));
    }
}
