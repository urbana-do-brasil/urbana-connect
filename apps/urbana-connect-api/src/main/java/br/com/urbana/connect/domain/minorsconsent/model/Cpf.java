package br.com.urbana.connect.domain.minorsconsent.model;

import java.util.Objects;

/**
 * Cadastro de pessoa física do responsável legal. The constructor is private:
 * every instance has eleven digits and valid check digits. The full number is
 * never rendered by {@link #toString()} and the durable adapters persist only
 * {@link #digits()}.
 */
public final class Cpf {
    private static final int LENGTH = 11;

    private final String digits;

    private Cpf(String digits) {
        this.digits = digits;
    }

    public static Cpf parse(String input) {
        String digits = input == null ? "" : input.replaceAll("\\D", "");
        if (digits.length() != LENGTH || allSameDigit(digits) || !validCheckDigits(digits)) {
            throw new IllegalArgumentException("CPF inválido");
        }
        return new Cpf(digits);
    }

    public String digits() {
        return digits;
    }

    public String formatted() {
        return digits.substring(0, 3) + "." + digits.substring(3, 6) + "."
                + digits.substring(6, 9) + "-" + digits.substring(9);
    }

    public String masked() {
        return "***.***.***-" + digits.substring(9);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Cpf cpf && digits.equals(cpf.digits);
    }

    @Override
    public int hashCode() {
        return Objects.hash(digits);
    }

    @Override
    public String toString() {
        return masked();
    }

    private static boolean allSameDigit(String digits) {
        return digits.chars().distinct().count() == 1;
    }

    private static boolean validCheckDigits(String digits) {
        int first = checkDigit(digits, 9, 10);
        int second = checkDigit(digits, 10, 11);
        return first == digits.charAt(9) - '0' && second == digits.charAt(10) - '0';
    }

    private static int checkDigit(String digits, int length, int initialWeight) {
        int sum = 0;
        for (int index = 0; index < length; index++) {
            sum += (digits.charAt(index) - '0') * (initialWeight - index);
        }
        int remainder = (sum * 10) % 11;
        return remainder == 10 ? 0 : remainder;
    }
}
