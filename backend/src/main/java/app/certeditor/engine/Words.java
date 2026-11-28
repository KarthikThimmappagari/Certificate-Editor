package app.certeditor.engine;

import java.time.LocalDate;
import java.time.format.TextStyle;
import java.util.Locale;

/** Numbers and dates in English words, as certificates print them ("Twenty-Sixth May Two Thousand Thirteen"). */
public final class Words {

    private static final String[] ONES = {"Zero", "One", "Two", "Three", "Four", "Five", "Six", "Seven", "Eight",
            "Nine", "Ten", "Eleven", "Twelve", "Thirteen", "Fourteen", "Fifteen", "Sixteen", "Seventeen",
            "Eighteen", "Nineteen"};
    private static final String[] TENS = {"", "", "Twenty", "Thirty", "Forty", "Fifty", "Sixty", "Seventy",
            "Eighty", "Ninety"};
    private static final String[] ORDINAL_ONES = {"Zeroth", "First", "Second", "Third", "Fourth", "Fifth", "Sixth",
            "Seventh", "Eighth", "Ninth", "Tenth", "Eleventh", "Twelfth", "Thirteenth", "Fourteenth", "Fifteenth",
            "Sixteenth", "Seventeenth", "Eighteenth", "Nineteenth"};
    private static final String[] ORDINAL_TENS = {"", "", "Twentieth", "Thirtieth"};

    private Words() { }

    public static String number(long n) {
        if (n < 0) return "Minus " + number(-n);
        if (n < 20) return ONES[(int) n];
        if (n < 100) return TENS[(int) (n / 10)] + (n % 10 != 0 ? "-" + ONES[(int) (n % 10)] : "");
        if (n < 1000) return ONES[(int) (n / 100)] + " Hundred" + (n % 100 != 0 ? " " + number(n % 100) : "");
        long[] units = {1_000_000_000L, 1_000_000L, 1_000L};
        String[] names = {"Billion", "Million", "Thousand"};
        for (int i = 0; i < units.length; i++) {
            if (n >= units[i]) {
                return number(n / units[i]) + " " + names[i] + (n % units[i] != 0 ? " " + number(n % units[i]) : "");
            }
        }
        return String.valueOf(n);
    }

    public static String ordinal(int n) {
        if (n < 20) return ORDINAL_ONES[n];
        if (n % 10 == 0 && n < 40) return ORDINAL_TENS[n / 10];
        return TENS[n / 10] + "-" + ORDINAL_ONES[n % 10];
    }

    public static String date(LocalDate d) {
        return ordinal(d.getDayOfMonth()) + " " + d.getMonth().getDisplayName(TextStyle.FULL, Locale.ENGLISH)
                + " " + number(d.getYear());
    }
}
