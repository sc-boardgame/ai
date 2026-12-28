package ai.strategist.context;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** The rules digest is a pure, stable extraction of the planning sections with ids kept and notes stripped. */
class RulesDigestTest {

    private static final String RULES = KnowledgeBase.rulesMarkdown();

    @Test
    void baseGameDigestKeepsPlanningRulesWithIdsAndDropsReaderAidsAndBroodWar() {
        String digest = RulesDigest.extract(RULES, false);
        assertEquals(digest, RulesDigest.extract(RULES, false), "byte-stable");
        List<String> ids = RulesDigest.ruleIds(digest);
        assertTrue(ids.contains("PLAN-BG-080"), "stack order rule");
        assertTrue(ids.contains("WIN-BG-070"), "End Draws Near rule");
        assertTrue(ids.contains("BTL-BG-040") && ids.contains("BTL-BG-300"), "battle draw and retreat rules");
        assertFalse(ids.contains("BTL-BG-100"), "battle mechanics are left to the tactician");
        assertTrue(ids.stream().noneMatch(id -> id.contains("-BW-")), "no Brood War rules in the base digest");
        assertTrue(ids.contains("SPO-BG-020"), "a base rule replaced under Brood War still governs the base game");
        assertFalse(digest.contains("~~"), "no strike-through markup");
        assertFalse(digest.contains("\n>"), "no blockquotes");
        assertFalse(digest.contains("_Tip:_") || digest.contains("_Note"), "no tips or notes");
        assertFalse(digest.contains("KEY-BG-020"), "keyword section is not a planning section");
        assertTrue(digest.contains("- [PLAN-BG-080] Within an order stack, the first order placed is at the bottom"), digest);
        assertTrue(ids.size() > 120, "expected well over a hundred rules, got " + ids.size());
    }

    @Test
    void theChatGetsTheRulesOfBattleTooAndNoRuleNumbers() {
        String talk = RulesDigest.forTalk(RULES, true);
        assertTrue(talk.contains("## BTL") && talk.contains("## KEY"));
        assertTrue(talk.contains("discard it at the start of the battle to gain +2 health"), "how a guard token works");
        assertFalse(Pattern.compile("[A-Z]-B[GW]-\\d{3}").matcher(talk).find());
    }

    @Test
    void broodWarDigestSwapsInTheReplacementsAndAddsTheExpansionSections() {
        String digest = RulesDigest.extract(RULES, true);
        List<String> ids = RulesDigest.ruleIds(digest);
        assertTrue(ids.contains("SPO-BW-025"));
        assertFalse(ids.contains("SPO-BG-020"), "the replaced base rule is dropped under Brood War");
        assertTrue(ids.contains("DEF-BW-010") || ids.stream().anyMatch(id -> id.startsWith("DEF-BW-")), "Defend rules present");
        assertTrue(ids.stream().anyMatch(id -> id.startsWith("LEAD-BW-")), "Leadership rules present");
        assertTrue(digest.contains("## DEF"));
        assertFalse(digest.contains("_(Brood War)_"), "source markers stripped");
    }
}
