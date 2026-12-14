package xyz.nexoria.fakeplayers;

import java.util.concurrent.ThreadLocalRandom;

/** Generates believable Minecraft usernames in mixed styles (max 16 chars, [A-Za-z0-9_]). */
public final class NameGen {
    private NameGen() { }

    private static final String[] FIRST = {"Kyle", "Liam", "Noah", "Ethan", "Mason", "Lucas", "Aiden", "Zoe", "Mia", "Ella", "Chloe", "Jake",
            "Ryan", "Tyler", "Josh", "Dylan", "Cody", "Brett", "Skye", "Luna", "Nate", "Owen", "Finn", "Jack", "Leo", "Max", "Sam", "Eli",
            "Ben", "Tom", "Zed", "Ava", "Ivy", "Kai", "Rex", "Cole", "Hugo", "Ruby", "Jade", "Troy", "Ross", "Dean", "Joel", "Neil", "Aron"};
    private static final String[] ADJ = {"Dark", "Swift", "Silent", "Crazy", "Lucky", "Frozen", "Toxic", "Epic", "Mad", "Sneaky", "Fast",
            "Rapid", "Wild", "Brave", "Cosmic", "Pixel", "Turbo", "Ghost", "Shadow", "Iron", "Golden", "Rusty", "Lazy", "Happy", "Salty",
            "Spicy", "Fluffy", "Tiny", "Giant", "Chill", "Mighty", "Royal", "Neon", "Lunar", "Solar"};
    private static final String[] NOUN = {"Wolf", "Fox", "Creeper", "Miner", "Builder", "Ninja", "Dragon", "Knight", "Panda", "Tiger", "Blaze",
            "Ender", "Zombie", "Slayer", "Hunter", "Archer", "Wizard", "Pirate", "Cat", "Bear", "Hawk", "Raven", "Storm", "Frost", "Ember",
            "Potato", "Waffle", "Taco", "Noodle", "Cookie", "Gamer", "Crafter", "Sniper", "Viking", "Shark"};
    private static final String[] SYL = {"ka", "ro", "mi", "ta", "zo", "ne", "lu", "vi", "sa", "do", "ra", "xe", "po", "ji", "mo", "ba",
            "fi", "gu", "he", "ko", "ni", "ze", "ar", "el", "on", "ix"};

    public static String generate() {
        for (int i = 0; i < 20; i++) {
            String n = attempt();
            if (n.length() >= 3 && n.length() <= 16 && n.matches("[A-Za-z0-9_]+")) return n;
        }
        return cap(pick(SYL) + pick(SYL) + pick(SYL)) + r(10, 99);
    }

    private static String attempt() {
        int style = r(0, 9);
        switch (style) {
            case 0: case 1: case 2: return simple();
            case 3: case 4: return gamer();
            case 5: case 6: return clean();
            case 7: return pick(ADJ) + (r(0, 1) == 0 ? "_" : "") + pick(NOUN) + (r(0, 2) == 0 ? String.valueOf(r(1, 99)) : "");
            case 8: return pick(FIRST) + pick(NOUN) + (r(0, 1) == 0 ? String.valueOf(r(1, 99)) : "");
            default: return (pick(FIRST) + pick(NOUN)).toLowerCase() + (r(0, 1) == 0 ? String.valueOf(r(1, 999)) : "");
        }
    }

    private static String simple() {
        String f = pick(FIRST);
        switch (r(0, 5)) {
            case 0: return f + "_" + r(1, 99);
            case 1: return f + r(1, 99);
            case 2: return f + r(2001, 2013);
            case 3: return f + "_" + pick(FIRST);
            case 4: return f + (r(0, 1) == 0 ? "_" : "") + pick(NOUN);
            default: return f + String.format("%02d", r(0, 99));
        }
    }

    private static String gamer() {
        String core = r(0, 1) == 0 ? pick(NOUN) : pick(ADJ) + pick(NOUN);
        String n;
        switch (r(0, 6)) {
            case 0: n = "xX" + core + "Xx"; break;
            case 1: n = "xX_" + core + "_Xx"; break;
            case 2: n = "The" + core; break;
            case 3: n = "Itz" + pick(FIRST); break;
            case 4: n = "Pro" + core; break;
            case 5: n = core + "YT"; break;
            default: n = core + "_" + r(1, 99);
        }
        if (r(0, 4) == 0) n = n.replace('a', '4').replace('e', '3').replace('o', '0');
        return n;
    }

    private static String clean() {
        int syl = r(2, 3);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < syl; i++) sb.append(pick(SYL));
        String n = cap(sb.toString());
        return r(0, 3) == 0 ? n + r(1, 9) : n;
    }

    private static String cap(String s) { return Character.toUpperCase(s.charAt(0)) + s.substring(1); }
    private static String pick(String[] a) { return a[ThreadLocalRandom.current().nextInt(a.length)]; }
    private static int r(int a, int b) { return ThreadLocalRandom.current().nextInt(a, b + 1); }
}
