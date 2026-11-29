package br.com.urbana.connect.domain.minorsconsent.model;

import java.util.Objects;

/** Fail-closed error shared by the private page, the service and the charge gate. */
public final class MinorConsentException extends RuntimeException {
    public enum Code {
        INVALID,
        NOT_FOUND,
        UNAVAILABLE,
        ALREADY_ACCEPTED,
        REQUIRED,
        STALE_REVISION,
        TERMS_STALE,
        PURGED,
        CONFLICT
    }

    private final Code code;

    public MinorConsentException(Code code, String message) {
        super(message);
        this.code = Objects.requireNonNull(code, "code");
    }

    public Code code() {
        return code;
    }

    public static MinorConsentException invalid(String message) {
        return new MinorConsentException(Code.INVALID, message);
    }

    public static MinorConsentException notFound() {
        return new MinorConsentException(Code.NOT_FOUND, "solicitação de consentimento não encontrada");
    }

    public static MinorConsentException unavailable() {
        return new MinorConsentException(Code.UNAVAILABLE, "este link de consentimento não está disponível");
    }

    public static MinorConsentException alreadyAccepted() {
        return new MinorConsentException(Code.ALREADY_ACCEPTED,
                "o consentimento desta unidade e revisão já foi registrado");
    }

    public static MinorConsentException required() {
        return new MinorConsentException(Code.REQUIRED,
                "a cobrança exige consentimento do responsável legal para esta unidade");
    }

    public static MinorConsentException staleRevision() {
        return new MinorConsentException(Code.STALE_REVISION,
                "o consentimento existente pertence a outra revisão do pedido");
    }

    public static MinorConsentException termsStale() {
        return new MinorConsentException(Code.TERMS_STALE,
                "o termo lido não corresponde à versão atual");
    }

    public static MinorConsentException purged() {
        return new MinorConsentException(Code.PURGED,
                "a unidade já teve o conteúdo expurgado e não aceita novo consentimento");
    }

    public static MinorConsentException conflict() {
        return new MinorConsentException(Code.CONFLICT,
                "o consentimento foi alterado por outra operação");
    }
}
