package ai.strategist.context;

import ai.api.CallKind;
import ai.brain.fixtures.Games;
import ai.brain.profile.PolicyProfile;
import ai.strategist.Prompt;
import ai.strategist.TokenEstimate;
import engine.catalog.Faction;
import engine.state.Frame;
import engine.state.PlayerId;
import java.nio.file.Files;
import java.nio.file.Path;

/** A manual probe: writes the rendered prompt for a real Planning position and prints tier sizes. */
public final class PromptSizeProbe {

    private PromptSizeProbe() {
    }

    public static void main(String[] args) throws Exception {
        Games.Position pos = Games.playUntil(11, false, s -> Games.topIs(s, Frame.PlanningFrame.class));
        PlayerId actor = pos.whoMayAct();
        var report = new ReportBuilder(Games.CATALOG).build(pos.inputFor(actor), pos.memories().get(actor),
                PolicyProfile.DEFAULT, ReportBuilder.Extras.background("g", CallKind.DEEP));
        Prompt p = new ContextBuilder(Games.CATALOG).prompt(report);
        for (Faction f : Faction.values()) {
            System.out.println(f + " prefix tokens: " + TokenEstimate.of(StaticPrefix.forFaction(Games.CATALOG, f, false))
                    + " / bw " + TokenEstimate.of(StaticPrefix.forFaction(Games.CATALOG, f, true)));
        }
        System.out.println("slow " + TokenEstimate.of(p.slowTier()) + " volatile " + TokenEstimate.of(p.volatileTier()));
        Path out = Path.of(args.length > 0 ? args[0] : "build/prompt-sample.txt");
        Files.createDirectories(out.getParent());
        Files.writeString(out, p.staticPrefix() + "\n\n=== USER ===\n\n" + p.userText());
        System.out.println("written " + out);
    }
}
