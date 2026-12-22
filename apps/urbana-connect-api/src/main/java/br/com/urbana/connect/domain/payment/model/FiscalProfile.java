package br.com.urbana.connect.domain.payment.model;

import java.time.Instant;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * Fiscal identity of the service taker, collected once per open order after
 * the applicable acceptances and before any charge is created. The CPF/CNPJ is
 * stored as digits only; the provider receives the same validated identity.
 */
public record FiscalProfile(
        String id,
        String conversationId,
        String contactId,
        FiscalPersonType personType,
        String name,
        String taxId,
        String email,
        String phone,
        FiscalAddress address,
        String asaasCustomerId,
        Instant createdAt,
        Instant updatedAt) {

    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");

    public FiscalProfile(String id, String conversationId, String contactId,
                         FiscalPersonType personType, String name, String taxId,
                         String email, FiscalAddress address, String asaasCustomerId,
                         Instant createdAt, Instant updatedAt) {
        this(id, conversationId, contactId, personType, name, taxId, email, null,
                address, asaasCustomerId, createdAt, updatedAt);
    }

    public FiscalProfile {
        id = require(id, "id");
        conversationId = require(conversationId, "conversationId");
        contactId = require(contactId, "contactId");
        name = require(name, "name");
        taxId = taxId(taxId);
        personType = personType == null ? inferPersonType(taxId) : personType;
        requirePersonTypeMatches(personType, taxId);
        email = require(email, "email");
        if (email.length() > 254 || !EMAIL.matcher(email).matches()) {
            throw new IllegalArgumentException("email must be a valid address");
        }
        phone = optionalPhone(phone);
        address = Objects.requireNonNull(address, "address");
        createdAt = Objects.requireNonNull(createdAt, "createdAt");
        updatedAt = Objects.requireNonNull(updatedAt, "updatedAt");
        if (updatedAt.isBefore(createdAt)) {
            throw new IllegalArgumentException("updatedAt cannot precede createdAt");
        }
    }

    public static FiscalProfile create(String id, String conversationId, String contactId,
                                       FiscalPersonType personType, String name, String taxId,
                                       String email, FiscalAddress address, Instant now) {
        return create(id, conversationId, contactId, personType, name, taxId, email, null,
                address, now);
    }

    public static FiscalProfile create(String id, String conversationId, String contactId,
                                       FiscalPersonType personType, String name, String taxId,
                                       String email, String phone, FiscalAddress address, Instant now) {
        return new FiscalProfile(id, conversationId, contactId, personType, name, taxId, email,
                phone, address, null, now, now);
    }

    public FiscalProfile withAsaasCustomer(String customerId, Instant now) {
        String next = require(customerId, "asaasCustomerId");
        if (next.equals(asaasCustomerId)) {
            return this;
        }
        return new FiscalProfile(id, conversationId, contactId, personType, name, taxId, email,
                phone, address, next, createdAt, Objects.requireNonNull(now, "now"));
    }

    public FiscalProfile withPhone(String value, Instant now) {
        String normalized = optionalPhone(value);
        if (Objects.equals(phone, normalized)) {
            return this;
        }
        return new FiscalProfile(id, conversationId, contactId, personType, name, taxId, email,
                normalized, address, asaasCustomerId, createdAt, Objects.requireNonNull(now, "now"));
    }

    /** True when only non-fiscal metadata (phone, provider id or timestamps) differs. */
    public boolean fiscalContentEquals(FiscalProfile other) {
        if (other == null) {
            return false;
        }
        return personType == other.personType
                && name.equals(other.name)
                && taxId.equals(other.taxId)
                && email.equals(other.email)
                && address.equals(other.address);
    }

    private static String optionalPhone(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = AsaasCustomerRequest.normalizeBrazilianPhone(value);
        if (normalized == null) {
            throw new IllegalArgumentException("phone must have 10 or 11 Brazilian digits");
        }
        return normalized;
    }

    public String maskedTaxId() {
        if (personType == FiscalPersonType.LEGAL_ENTITY) {
            return taxId.substring(0, 2) + ".***.***/****-" + taxId.substring(12);
        }
        return taxId.substring(0, 3) + ".***.***-" + taxId.substring(9);
    }

    private static String taxId(String value) {
        String digits = require(value, "taxId").replaceAll("\\D", "");
        if (digits.length() == 11) {
            if (!validCpf(digits)) {
                throw new IllegalArgumentException("CPF check digits are invalid");
            }
            return digits;
        }
        if (digits.length() == 14) {
            if (!validCnpj(digits)) {
                throw new IllegalArgumentException("CNPJ check digits are invalid");
            }
            return digits;
        }
        throw new IllegalArgumentException("taxId must be a CPF with 11 or a CNPJ with 14 digits");
    }

    private static FiscalPersonType inferPersonType(String taxId) {
        return taxId.length() == 11 ? FiscalPersonType.INDIVIDUAL : FiscalPersonType.LEGAL_ENTITY;
    }

    private static void requirePersonTypeMatches(FiscalPersonType personType, String taxId) {
        if (personType == FiscalPersonType.INDIVIDUAL && taxId.length() != 11) {
            throw new IllegalArgumentException("personType PF requires an 11-digit CPF");
        }
        if (personType == FiscalPersonType.LEGAL_ENTITY && taxId.length() != 14) {
            throw new IllegalArgumentException("personType PJ requires a 14-digit CNPJ");
        }
    }

    private static boolean validCpf(String value) {
        if (allSame(value)) {
            return false;
        }
        int first = checkDigit(value, 9, 10);
        int second = checkDigit(value, 10, 11);
        return value.charAt(9) - '0' == first && value.charAt(10) - '0' == second;
    }

    private static int checkDigit(String value, int length, int weightStart) {
        int sum = 0;
        for (int index = 0; index < length; index++) {
            sum += (value.charAt(index) - '0') * (weightStart - index);
        }
        int remainder = (sum * 10) % 11;
        return remainder == 10 ? 0 : remainder;
    }

    private static boolean validCnpj(String value) {
        if (allSame(value)) {
            return false;
        }
        int first = cnpjDigit(value, 12, new int[]{5, 4, 3, 2, 9, 8, 7, 6, 5, 4, 3, 2});
        int second = cnpjDigit(value, 13,
                new int[]{6, 5, 4, 3, 2, 9, 8, 7, 6, 5, 4, 3, 2});
        return value.charAt(12) - '0' == first && value.charAt(13) - '0' == second;
    }

    private static int cnpjDigit(String value, int length, int[] weights) {
        int sum = 0;
        for (int index = 0; index < length; index++) {
            sum += (value.charAt(index) - '0') * weights[index];
        }
        int remainder = sum % 11;
        return remainder < 2 ? 0 : 11 - remainder;
    }

    private static boolean allSame(String value) {
        char first = value.charAt(0);
        for (int index = 1; index < value.length(); index++) {
            if (value.charAt(index) != first) {
                return false;
            }
        }
        return true;
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value.trim();
    }
}
