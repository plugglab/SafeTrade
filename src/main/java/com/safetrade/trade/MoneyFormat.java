package com.safetrade.trade;

import java.math.BigDecimal;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.Locale;

/**
 * Shared money formatting so every GUI, chat message and webhook shows amounts the same way.
 */
public final class MoneyFormat {

    private MoneyFormat() {
    }

    /** 1234567.5 -> "1,234,567.5" (max 2 decimals, no trailing zeros). */
    public static String format(double amount) {
        DecimalFormat format = new DecimalFormat("#,##0.##", DecimalFormatSymbols.getInstance(Locale.US));
        return format.format(amount);
    }

    /** BigDecimal -> plain string without exponent or trailing zeros ("100", "0.5"). */
    public static String plain(BigDecimal value) {
        if (value.signum() == 0) {
            return "0";
        }
        return value.stripTrailingZeros().toPlainString();
    }
}
