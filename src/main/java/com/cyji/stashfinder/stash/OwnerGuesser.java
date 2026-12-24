package com.cyji.stashfinder.stash;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Guesses whose base it is from sign text. Pure Java. */
public final class OwnerGuesser {
    private static final String NAME = "([A-Za-z0-9_]{3,16})";

    // {pattern, score}: how strongly the wording says "this is mine"
    private static final Object[][] RULES = {
        {Pattern.compile("(?i)\\b(?:owner|owned by|property of|belongs to|home of|base of|stash of)\\s*[:\\-]?\\s*" + NAME), 10},
        {Pattern.compile("(?i)\\b" + NAME + "(?:'s|’s)\\s+(?:base|stash|house|home|stuff|chest|chests|loot|storage|shulkers?|room|farm)\\b"), 9},
        {Pattern.compile("(?i)\\b(?:built by|made by|base by|by)\\s*[:\\-]?\\s*" + NAME), 7},
        {Pattern.compile("(?i)\\b" + NAME + "\\s+(?:was here|lives here)"), 4},
        {Pattern.compile("^\\s*[-~]\\s*" + NAME + "\\s*[-~]?\\s*$"), 4},
    };

    // looks like a username rather than a word: an underscore, or letters mixed with digits
    private static final Pattern HANDLE = Pattern.compile(
        "\\b(?=[A-Za-z0-9_]*[A-Za-z])(?=[A-Za-z0-9_]*(?:_|\\d[A-Za-z]|[A-Za-z]{3}\\d))[A-Za-z0-9_]{4,16}\\b");

    private static final Set<String> NOT_NAMES = Set.of(
        "the", "and", "for", "you", "your", "our", "this", "that", "here", "there", "not", "all", "one", "who",
        "base", "stash", "home", "house", "chest", "chests", "food", "tools", "loot", "storage", "farm", "hand",
        "me", "him", "her", "them", "someone", "nobody", "anyone", "everyone", "today", "kit", "kits", "gear",
        "order", "way", "now", "far", "mine", "iron", "gold", "wood", "stone", "diamond", "diamonds");

    private OwnerGuesser() {}

    /**
     * @param signs       one string per sign side, lines separated by newlines
     * @param onlineNames names from the tab list, which count wherever they appear
     * @return the most likely name, or "Unknown"
     */
    public static String guess(List<String> signs, Collection<String> onlineNames) {
        Map<String, Integer> scores = new LinkedHashMap<>();
        Map<String, String> spelling = new LinkedHashMap<>();

        for (String sign : signs) {
            // match within a line and across lines ("Property of" / "Steve")
            List<String> texts = new ArrayList<>(List.of(sign.split("\n")));
            texts.add(sign.replace('\n', ' ').trim().replaceAll("\\s+", " "));

            Map<String, Integer> onThisSign = new LinkedHashMap<>();
            for (String text : texts) {
                for (Object[] rule : RULES) {
                    Matcher m = ((Pattern) rule[0]).matcher(text);
                    while (m.find()) offer(onThisSign, spelling, m.group(1), (Integer) rule[1]);
                }
                Matcher handle = HANDLE.matcher(text);
                while (handle.find()) offer(onThisSign, spelling, handle.group(), 3);
                for (String name : onlineNames) {
                    if (name.length() >= 3 && Pattern.compile("(?i)(?<![A-Za-z0-9_])" + Pattern.quote(name) + "(?![A-Za-z0-9_])")
                        .matcher(text).find()) {
                        offer(onThisSign, spelling, name, 6);
                    }
                }
            }
            onThisSign.forEach((name, score) -> scores.merge(name, score, Integer::sum));
        }

        return scores.entrySet().stream()
            .max(Map.Entry.comparingByValue())
            .map(e -> spelling.get(e.getKey()))
            .orElse("Unknown");
    }

    private static void offer(Map<String, Integer> scores, Map<String, String> spelling, String name, int score) {
        String key = name.toLowerCase(Locale.ROOT);
        if (NOT_NAMES.contains(key) || name.chars().allMatch(Character::isDigit)) return;
        spelling.putIfAbsent(key, name);
        scores.merge(key, score, Math::max);
    }
}
