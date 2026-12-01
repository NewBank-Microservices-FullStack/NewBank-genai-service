package com.newbank.microservices.genai;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * PCI-DSS / PII redaction helper for banking telemetry, audit logs, and model output scrubbing.
 */
public final class PiiMasker {

    private static final Pattern PAN_PATTERN = Pattern.compile("\\b\\d(?:[ -]?\\d){12,18}\\b");
    private static final Pattern SSN_PATTERN = Pattern.compile("\\b\\d{3}-\\d{2}-(\\d{4})\\b");
    private static final Pattern EMAIL_PATTERN = Pattern.compile("\\b([A-Za-z0-9._%+-])[A-Za-z0-9._%+-]*@([A-Za-z0-9.-]+\\.[A-Za-z]{2,})\\b");
    private static final Pattern SECRET_PATTERN = Pattern.compile(
        "(?i)(Bearer\\s+[A-Za-z0-9\\-._~+/]+=*|sk-[A-Za-z0-9\\-_]{16,}|-----BEGIN [A-Z ]*PRIVATE KEY-----[\\s\\S]*?-----END [A-Z ]*PRIVATE KEY-----)");
    private static final Pattern HIGH_RISK_SECRET = Pattern.compile(
        "(?i)(-----BEGIN [A-Z ]*PRIVATE KEY-----|\\bsk-(?:proj-|live-|test-)?[A-Za-z0-9]{20,}\\b)");

    private PiiMasker() {
    }

    /** Redact PANs, SSNs, emails, and secrets/tokens from text. */
    public static String maskSensitive(String input) {
        if (input == null || input.isEmpty()) {
            return input;
        }
        String masked = SECRET_PATTERN.matcher(input).replaceAll("[REDACTED_SECRET]");
        masked = SSN_PATTERN.matcher(masked).replaceAll("***-**-$1");
        masked = EMAIL_PATTERN.matcher(masked).replaceAll("$1***@$2");
        masked = maskCardNumbers(masked);
        return masked;
    }

    /** True if input appears to contain raw private keys or API secrets. */
    public static boolean containsHighRiskSecret(String input) {
        return input != null && HIGH_RISK_SECRET.matcher(input).find();
    }

    /** Mask phone numbers keeping only last 4 digits. */
    public static String maskPhone(String phone) {
        if (phone == null || phone.isBlank()) {
            return "";
        }
        String digits = phone.replaceAll("\\D", "");
        if (digits.length() <= 4) {
            return "****";
        }
        return "***-***-" + digits.substring(digits.length() - 4);
    }

    private static String maskCardNumbers(String input) {
        Matcher matcher = PAN_PATTERN.matcher(input);
        StringBuilder sb = new StringBuilder();
        while (matcher.find()) {
            String candidate = matcher.group();
            String digits = candidate.replaceAll("\\D", "");
            if (digits.length() >= 13 && digits.length() <= 19 && passesLuhn(digits)) {
                String replacement = "****-****-****-" + digits.substring(digits.length() - 4);
                matcher.appendReplacement(sb, Matcher.quoteReplacement(replacement));
            }
            else {
                matcher.appendReplacement(sb, Matcher.quoteReplacement(candidate));
            }
        }
        matcher.appendTail(sb);
        return sb.toString();
    }

    static boolean passesLuhn(String digits) {
        int sum = 0;
        boolean alternate = false;
        for (int i = digits.length() - 1; i >= 0; i--) {
            int n = digits.charAt(i) - '0';
            if (alternate) {
                n *= 2;
                if (n > 9) {
                    n = (n % 10) + 1;
                }
            }
            sum += n;
            alternate = !alternate;
        }
        return sum % 10 == 0;
    }
}
