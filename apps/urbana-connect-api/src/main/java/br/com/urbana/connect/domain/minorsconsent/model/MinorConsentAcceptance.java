package br.com.urbana.connect.domain.minorsconsent.model;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;

/**
 * Immutable acceptance separate from the general terms audit. The guardian's
 * CPF is kept only as eleven digits; every rendered representation is masked.
 * The record stores the unit, the order revision and the exact term version and
 * hash that the guardian read.
 */
public record MinorConsentAcceptance(
        String id,
        String requestId,
        long requestRevision,
        String conversationId,
        String contactId,
        String contractingUnitId,
        String serviceType,
        String environmentLabel,
        long orderRevision,
        String termsVersion,
        String termsHash,
        String guardianName,
        Cpf guardianCpf,
        String guardianAddress,
        String guardianContact,
        String guardianEmail,
        String childName,
        LocalDate childBirthDate,
        String declarationText,
        Instant acceptedAt,
        Instant recordedAt,
        long version) {

    public static final String DECLARATION =
            "Declaro estar ciente e concordo expressamente com a coleta, uso, armazenamento e "
                    + "compartilhamento (quando necessário e conforme descrito acima) dos dados "
                    + "pessoais da Criança, para os fins especificados neste documento.";

    public MinorConsentAcceptance {
        id = require(id, "id");
        requestId = require(requestId, "requestId");
        if (requestRevision < 1 || orderRevision < 0 || version < 0) {
            throw new IllegalArgumentException("consent revisions and version are invalid");
        }
        conversationId = require(conversationId, "conversationId");
        contactId = require(contactId, "contactId");
        contractingUnitId = require(contractingUnitId, "contractingUnitId");
        serviceType = require(serviceType, "serviceType");
        environmentLabel = require(environmentLabel, "environmentLabel");
        termsVersion = require(termsVersion, "termsVersion");
        termsHash = require(termsHash, "termsHash");
        if (!termsHash.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("termsHash must be a lowercase SHA-256 hex value");
        }
        guardianName = require(guardianName, "guardianName");
        guardianCpf = Objects.requireNonNull(guardianCpf, "guardianCpf");
        guardianAddress = require(guardianAddress, "guardianAddress");
        guardianContact = require(guardianContact, "guardianContact");
        if (digits(guardianContact).length() < 10 || digits(guardianContact).length() > 11) {
            throw new IllegalArgumentException("guardianContact must have 10 or 11 digits");
        }
        guardianEmail = require(guardianEmail, "guardianEmail");
        if (!guardianEmail.matches("[^@\\s]+@[^@\\s]+\\.[^@\\s]+")) {
            throw new IllegalArgumentException("guardianEmail is invalid");
        }
        childName = require(childName, "childName");
        childBirthDate = Objects.requireNonNull(childBirthDate, "childBirthDate");
        declarationText = require(declarationText, "declarationText");
        acceptedAt = Objects.requireNonNull(acceptedAt, "acceptedAt");
        recordedAt = Objects.requireNonNull(recordedAt, "recordedAt");
    }

    public static MinorConsentAcceptance record(MinorConsentRequest request, String id,
                                                String guardianName, Cpf guardianCpf,
                                                String guardianAddress, String guardianContact,
                                                String guardianEmail, String childName,
                                                LocalDate childBirthDate, LocalDate today,
                                                Instant now) {
        Objects.requireNonNull(request, "request");
        Objects.requireNonNull(today, "today");
        if (childBirthDate == null || !childBirthDate.isBefore(today)
                || !childBirthDate.plusYears(18).isAfter(today)) {
            throw MinorConsentException.invalid("a criança ou adolescente deve ter menos de 18 anos");
        }
        return new MinorConsentAcceptance(id, request.id(), request.requestRevision(),
                request.conversationId(), request.contactId(), request.contractingUnitId(),
                request.serviceType(), request.environmentLabel(), request.orderRevision(),
                request.terms().version(), request.terms().hash(), guardianName, guardianCpf,
                guardianAddress, guardianContact, guardianEmail, childName, childBirthDate,
                DECLARATION, Objects.requireNonNull(now, "now"), now, 0);
    }

    public String cpfMasked() {
        return guardianCpf.masked();
    }

    @Override
    public String toString() {
        return "MinorConsentAcceptance[id=" + id + ", unit=" + contractingUnitId
                + ", orderRevision=" + orderRevision + ", cpf=" + guardianCpf.masked() + "]";
    }

    private static String require(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        return value.trim();
    }

    private static String digits(String value) {
        return value == null ? "" : value.replaceAll("\\D", "");
    }
}
