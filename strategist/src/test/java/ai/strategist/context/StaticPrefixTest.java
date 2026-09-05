package ai.strategist.context;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.brain.fixtures.Games;
import ai.strategist.TokenEstimate;
import engine.catalog.Faction;
import org.junit.jupiter.api.Test;

/** S3 done-when: the prefix is byte-stable per faction and ruleset and carries every static section. */
class StaticPrefixTest {

    @Test
    void prefixIsByteStableAndDiffersPerFactionAndRuleset() {
        String a = StaticPrefix.build(Games.CATALOG, Faction.KERRIGAN, false, KnowledgeBase.rulesMarkdown());
        String b = StaticPrefix.build(Games.CATALOG, Faction.KERRIGAN, false, KnowledgeBase.rulesMarkdown());
        assertEquals(a, b);
        assertEquals(a, StaticPrefix.forFaction(Games.CATALOG, Faction.KERRIGAN, false));
        assertNotEquals(a, StaticPrefix.forFaction(Games.CATALOG, Faction.RAYNOR, false));
        assertNotEquals(a, StaticPrefix.forFaction(Games.CATALOG, Faction.KERRIGAN, true));
    }

    @Test
    void prefixCarriesRulesSheetTechnologyEventsKnowledgePlaybookAndSchema() {
        String p = StaticPrefix.forFaction(Games.CATALOG, Faction.KERRIGAN, false);
        assertTrue(p.contains("# Rules digest"));
        assertTrue(p.contains("[PLAN-BG-080]"));
        assertTrue(p.contains("# Faction sheet: Kerrigan (Zerg)"));
        assertTrue(p.contains("Zergling [zerg_zergling]"), "unit rows carry printed name and id");
        assertTrue(p.contains("Special victory"));
        assertTrue(p.contains("conquest-point areas"));
        assertTrue(p.contains("# Technology cards"));
        assertTrue(p.contains("# Combat deck composition"));
        assertTrue(p.contains("# Event cards"));
        assertTrue(p.contains("The End Draws Near: Stage"));
        assertTrue(p.contains("# Strategy guide"));
        assertTrue(p.contains("[RCH-BG-010, EXEC-BG-050]"), "knowledge items cite rule ids");
        assertTrue(p.contains("## The playbook"));
        assertTrue(p.contains("- EXPAND_FOUND_BASE:"));
        assertTrue(p.contains("# Kerrigan (Zerg)"));
        assertTrue(p.contains("ruthless"));
        assertTrue(p.contains("## Plan schema"));
        assertTrue(p.contains("\"contingencies\""));
        int tokens = TokenEstimate.of(p);
        assertTrue(tokens >= 8_000 && tokens <= 24_000, "docs/architecture.md §5.6.2 sizes the prefix at 12–18K tokens; got " + tokens);
    }

    @Test
    void everyFactionHasAKnowledgeSectionWithAPersonaAndRuleIds() {
        for (Faction f : Faction.values()) {
            String k = KnowledgeBase.faction(f);
            assertTrue(k.startsWith("# "), f.name());
            assertTrue(k.contains("Persona:"), f.name());
            assertTrue(k.matches("(?s).*\\[[A-Z]+-B[GW]-\\d+.*"), f.name() + " cites rule ids");
            assertTrue(!KnowledgeBase.persona(f).isBlank());
            for (boolean bw : new boolean[] {false, true}) {
                String p = StaticPrefix.forFaction(Games.CATALOG, f, bw);
                assertTrue(p.contains(f == Faction.ALDARIS ? "Special objective (WIN-BG-110, WIN-BG-120)" : "Special victory (WIN-BG-040"),
                        f + " " + bw);
                int tokens = TokenEstimate.of(p);
                assertTrue(tokens >= 8_000 && tokens <= 24_000, f + " " + bw + ": " + tokens);
            }
        }
        assertTrue(KnowledgeBase.general().contains("[WIN-BG-070]"));
    }
}
