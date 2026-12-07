package br.com.urbana.connect.infrastructure.whatsapp;

import java.util.regex.Pattern;

public final class MetaRecipient {
    // Legacy mobile prefixes 8 and 9 can be distinguished from eight-digit fixed lines.
    private static final Pattern BRAZILIAN_MOBILE_WITHOUT_NINTH_DIGIT =
        Pattern.compile("(\\+?55[1-9][0-9])([89][0-9]{7})");

    private MetaRecipient() {
    }

    public static String forPhoneNumber(String phoneNumber) {
        var mobile = BRAZILIAN_MOBILE_WITHOUT_NINTH_DIGIT.matcher(phoneNumber);
        if (mobile.matches()) {
            return mobile.group(1) + "9" + mobile.group(2);
        }
        return phoneNumber;
    }
}
