package ai.strategist.context;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The rules digest of the static prefix (docs/architecture.md §5.6.2, tier 1.1): a pure function
 * from the engine's {@code docs/rules.md} to the sections a planner needs, with rule ids kept and
 * every reader aid (blockquoted examples, tips and notes) and implementation remark stripped.
 * Under the base game the {@code -BW-} rules are dropped and a struck-through base rule is kept
 * with its text (it still governs base play); under Brood War the replacement is kept instead.
 * Battle resolution keeps only the card draw and the outcome/retreat rules.
 */
public final class RulesDigest {

    /** The planning sections, in the rulebook's order. */
    static final List<String> SECTIONS = List.of("RND", "PLAN", "EXEC", "REGR", "WIN", "RES", "BLD", "UNIT", "MOB", "RCH",
            "CBT", "BTL", "SPO", "MOD");
    static final List<String> BROOD_WAR_SECTIONS = List.of("DEF", "INST", "LEAD", "HERO");

    private static final Pattern RULE = Pattern.compile("^- (~~)?\\*\\*\\[([A-Z]+)-(BG|BW)-(\\d+)\\]\\*\\*(~~)?\\s*+(.*)$");
    private static final Pattern SECTION = Pattern.compile("^## ([A-Z]+) — (.*)$");
    private static final Pattern MARKER = Pattern.compile("\\*\\*\\(replaced under Brood War → [A-Z-]+\\d+\\)\\*\\*\\s*|_\\((Brood War|supersedes [^)]*)\\)_\\s*");
    private static final Set<Integer> BATTLE_KEPT = Set.of(40);

    private RulesDigest() {
    }

    public static String extract(String rulesMarkdown, boolean broodWar) {
        StringBuilder out = new StringBuilder("# Rules digest\n\nRule ids in brackets are the engine's; cite them in notes.\n");
        String section = null;
        StringBuilder rule = null;
        boolean keepRule = false;
        for (String line : rulesMarkdown.split("\n", -1)) {
            Matcher s = SECTION.matcher(line);
            if (s.matches()) {
                flush(out, rule, keepRule);
                rule = null;
                String prefix = s.group(1);
                boolean wanted = SECTIONS.contains(prefix) || (broodWar && BROOD_WAR_SECTIONS.contains(prefix));
                section = wanted ? prefix : null;
                if (wanted) {
                    out.append("\n## ").append(prefix).append(" — ").append(s.group(2).trim()).append('\n');
                }
                continue;
            }
            if (section == null) {
                continue;
            }
            Matcher r = RULE.matcher(line);
            if (r.matches()) {
                flush(out, rule, keepRule);
                boolean struck = r.group(1) != null;
                boolean bw = r.group(3).equals("BW");
                int number = Integer.parseInt(r.group(4));
                keepRule = broodWar ? !struck : !bw;
                if (keepRule && section.equals("BTL")) {
                    keepRule = number >= 250 || BATTLE_KEPT.contains(number);
                }
                rule = new StringBuilder("- [").append(r.group(2)).append('-').append(r.group(3)).append('-')
                        .append(r.group(4)).append("] ").append(r.group(6).trim());
                continue;
            }
            if (rule == null) {
                continue;
            }
            String trimmed = line.trim();
            if (trimmed.startsWith(">") || trimmed.isEmpty() || trimmed.equals("---") || line.startsWith("- ") || line.startsWith("#")) {
                // A reader aid, a blank line or another list item ends the rule's continuation.
                flush(out, rule, keepRule);
                rule = null;
                continue;
            }
            rule.append(' ').append(trimmed);
        }
        flush(out, rule, keepRule);
        return out.toString();
    }

    private static void flush(StringBuilder out, StringBuilder rule, boolean keep) {
        if (rule == null || !keep) {
            return;
        }
        String text = MARKER.matcher(rule).replaceAll("");
        text = text.replaceAll("\\s+", " ").replaceAll("\\*\\*", "").replaceAll("`", "").trim();
        out.append(text).append('\n');
    }

    /** The ids the digest cites, in order. */
    public static List<String> ruleIds(String digest) {
        List<String> ids = new ArrayList<>();
        Matcher m = Pattern.compile("^- \\[([A-Z]+-B[GW]-\\d+)\\]", Pattern.MULTILINE).matcher(digest);
        while (m.find()) {
            ids.add(m.group(1));
        }
        return ids;
    }
}
