package com.releaseguard.core.requirement;

import com.releaseguard.core.requirement.Requirements.Criterion;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class RequirementHints {

    public record Hint(String at, String code, String message, boolean blocking) {
    }

    private static final Pattern UNFINISHED = Pattern.compile("\\b(TBD|TBC)\\b|\\bTODO:|\\?\\?\\?");
    private static final Pattern VAGUE = Pattern.compile("\\b(fast|quick|quickly|slowly|easy|easily|intuitive|user[- ]friendly|appropriate|appropriately|properly|"
            + "correctly|adequate|reasonable|nicely|seamless|seamlessly|smoothly|robust|efficiently|as expected|as needed|and so on|etc)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern OPEN = Pattern.compile("\\b(may|might|maybe|possibly|if possible|several|various)\\b");

    private RequirementHints() {
    }

    public static List<Hint> find(String title, String description, List<Criterion> criteria) {
        List<Hint> hints = new ArrayList<>();
        words("title", title, hints);
        words("description", description, hints);
        Map<String, String> seen = new HashMap<>();
        for (Criterion c : criteria) {
            words(c.key(), c.description(), hints);
            String plain = c.description().toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").strip();
            if (plain.split(" ").length < 4) {
                hints.add(new Hint(c.key(), "TOO_SHORT", "This is very short. Say what a person does and what they see then.", false));
            }
            String first = seen.putIfAbsent(plain, c.key());
            if (first != null) {
                hints.add(new Hint(c.key(), "REPEATED", "This says the same as " + first + ".", false));
            }
        }
        return hints;
    }

    private static void words(String at, String text, List<Hint> hints) {
        Matcher unfinished = UNFINISHED.matcher(text);
        if (unfinished.find()) {
            hints.add(new Hint(at, "UNFINISHED", "“" + unfinished.group() + "” marks something that is still missing. Complete it before generating tests.", true));
        }
        Matcher vague = VAGUE.matcher(text);
        if (vague.find()) {
            hints.add(new Hint(at, "VAGUE", "“" + vague.group() + "” can mean different things. Say what a person sees, or give a number.", false));
        }
        Matcher open = OPEN.matcher(text);
        if (open.find()) {
            hints.add(new Hint(at, "OPEN_WORDING", "“" + open.group() + "” leaves open what must happen. Say exactly when and what.", false));
        }
    }
}
