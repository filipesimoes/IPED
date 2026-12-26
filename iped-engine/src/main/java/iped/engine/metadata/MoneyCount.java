package iped.engine.metadata;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MoneyCount extends ValueCount implements Comparable<MoneyCount> {

    private static final Pattern STRIP_PATTERN = Pattern.compile("[\\$\\s\\.\\,]");
    private static final Pattern NON_DIGIT_PATTERN = Pattern.compile("[^0-9\\-]");

    protected long money;

    public MoneyCount(LookupOrd lo, int ord, int count) {
        super(lo, ord, count);
        this.money = parseMoneyRank(getVal());
    }

    public static long parseMoneyRank(String val) {
        if (val == null || val.isEmpty()) {
            return 0L;
        }
        String s = val.trim();
        if (s.length() >= 3) {
            char centChar = s.charAt(s.length() - 3);
            if (centChar == '.' || centChar == ',') {
                s = s.substring(0, s.length() - 3);
            }
        }
        Matcher matcher = STRIP_PATTERN.matcher(s);
        String cleaned = matcher.replaceAll("");
        try {
            return Long.parseLong(cleaned);
        } catch (NumberFormatException e) {
            String digits = NON_DIGIT_PATTERN.matcher(cleaned).replaceAll("");
            if (digits.isEmpty() || "-".equals(digits)) {
                return 0L;
            }
            try {
                return Long.parseLong(digits);
            } catch (NumberFormatException ex) {
                return 0L;
            }
        }
    }

    public long getMoney() {
        return money;
    }

    @Override
    public int compareTo(MoneyCount o) {
        return Long.compare(o.money, this.money);
    }
}
