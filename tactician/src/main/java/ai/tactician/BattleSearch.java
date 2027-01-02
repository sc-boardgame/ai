package ai.tactician;

import ai.brain.board.Board;
import ai.brain.reflex.policies.BattlePolicy;
import ai.brain.router.Cluster;
import ai.brain.seat.Candidate;
import ai.brain.seat.Decision;
import ai.brain.seat.SeatInput;
import ai.brain.seat.SeatMemory;
import engine.catalog.Catalog;
import engine.command.Command;
import engine.state.BattleSide;
import engine.state.Frame;
import engine.state.Skirmish;
import engine.state.UnitId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * The battle sub-search (docs/architecture.md §5.4, "Inside a battle"): for skirmish arrangement,
 * support assignment, Combat-card placement and retreats, the offered commands are the candidate
 * set — pre-ranked by the reflex battle heuristics, cut to the top {@code k}, with card placements
 * collapsed so cards that yield the same attack/health values in the skirmish are tried once — and
 * each is evaluated by {@link Search} to the end of the battle. Confirms are taken when nothing
 * else is offered.
 */
public final class BattleSearch {

    private final Catalog catalog;
    private final Search search;
    private final int topK;
    private final int samples;
    private final int stepCap;

    public BattleSearch(Catalog catalog, Search search, int topK, int samples, int stepCap) {
        this.catalog = catalog;
        this.search = search;
        this.topK = topK;
        this.samples = samples;
        this.stepCap = stepCap;
    }

    /** Empty when the cluster is not a battle choice worth searching (the reflex answer stands). */
    public Optional<Decision> decide(Cluster cluster, SeatInput input, SeatMemory memory, Decision reflexAnswer) {
        if (!(input.view().state().flow().stack().get(0) instanceof Frame.BattleFrame battle)) {
            return Optional.empty();
        }
        List<Command> candidates = switch (cluster) {
            case BATTLE_ARRANGEMENT -> ofKind(input, Command.PairSkirmish.class);
            case BATTLE_SUPPORT -> ofKind(input, Command.AssignSupport.class);
            case BATTLE_CARD_PLACEMENT -> cardCandidates(input, battle);
            case BATTLE_RETREAT -> ofKind(input, Command.Retreat.class);
            case BATTLE_START_ABILITIES -> eventCards(input, reflexAnswer);
            default -> List.of();
        };
        if (candidates.size() < 2 || BattlePolicy.SACRIFICE.equals(reflexAnswer.provider())
                || reflexAnswer.command() instanceof Command.ChooseAdaptiveStrategyCard) {
            // A skirmish no card of ours can turn (SkirmishOutlook) is not a question for a rollout:
            // the samples draw the opponent's face-down card blind from his pool, so a few of them
            // hand him a card that does not match his unit and let our best card "win" there —
            // the same re-opened question as TacticalBot.preferredVariants, with the same answer.
            return Optional.empty();
        }
        // Reflex's own ranking first, so the cut keeps what the heuristics like.
        Map<Command, Double> reflexScore = new HashMap<>();
        for (Candidate c : reflexAnswer.candidates()) {
            reflexScore.put(c.command(), c.score());
        }
        candidates.sort(Comparator.comparingDouble((Command c) -> -reflexScore.getOrDefault(c, Double.NEGATIVE_INFINITY)));
        if (candidates.size() > topK) {
            candidates = new ArrayList<>(candidates.subList(0, topK));
        }
        if (!candidates.contains(reflexAnswer.command()) && input.legal().contains(reflexAnswer.command())) {
            candidates.add(reflexAnswer.command());
        }
        List<Candidate> scored = search.evaluate(input, memory, candidates,
                Rollout.Horizon.orderResolved(battle.order()), samples, stepCap);
        Candidate best = null;
        for (Candidate c : scored) {
            if (Double.isNaN(c.score())) {
                continue;
            }
            // An Event card is gone once used, so it has to be worth more than passing by what a card is worth.
            double cost = cluster == Cluster.BATTLE_START_ABILITIES && c.command() != reflexAnswer.command() ? EVENT_CARD_WORTH : 0;
            if (best == null || c.score() - cost > best.score() + 1e-9) {
                best = new Candidate(c.command(), c.score() - cost);
            }
        }
        if (best == null) {
            return Optional.empty();
        }
        return Optional.of(new Decision(best.command(), cluster, "tactician.battle", scored, Optional.empty()));
    }

    /** On the evaluator's scale: two units of army strength. */
    private static final double EVENT_CARD_WORTH = 2;

    /**
     * What the reflex layer does as the battle starts (a hero's or a technology's ability, or nothing),
     * and the Event cards in play that could take its place: one ability a battle ({@code BTL-BG-030}).
     * None while there is a guard token to use, which comes on top.
     */
    private static List<Command> eventCards(SeatInput input, Decision reflexAnswer) {
        if (reflexAnswer.command() instanceof Command.UseGuardToken) {
            return List.of();
        }
        List<Command> out = new ArrayList<>(List.of(reflexAnswer.command()));
        out.addAll(ofKind(input, Command.UseEventCardStartOfBattleAbility.class));
        out.addAll(ofKind(input, Command.UseRetreatEventCard.class));
        return out;
    }

    private static <C extends Command> List<Command> ofKind(SeatInput input, Class<C> kind) {
        List<Command> out = new ArrayList<>();
        for (Command c : input.legal()) {
            if (kind.isInstance(c)) {
                out.add(c);
            }
        }
        return out;
    }

    /**
     * Standard-card placements for the skirmish with the most at stake, one per distinct resulting
     * value pair, plus the deck play for it; reinforcements and confirms are left to reflex.
     */
    private List<Command> cardCandidates(SeatInput input, Frame.BattleFrame battle) {
        Board b = new Board(input.view(), catalog);
        BattleSide side = BattlePolicy.sideOf(b, battle);
        int best = -1;
        double bestStake = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < battle.skirmishes().size(); i++) {
            Skirmish sk = battle.skirmishes().get(i);
            if (sk.cardsOf(side).standard().isPresent()) {
                continue;
            }
            final int index = i;
            boolean placeable = input.legal().stream().anyMatch(c -> c instanceof Command.PlaceStandardCard p && p.skirmishIndex() == index
                    || c instanceof Command.PlaceCombatCardFromDeck d && d.skirmishIndex() == index);
            if (!placeable) {
                continue;
            }
            double stake = b.strength(sk.attackerUnit()) + b.strength(sk.defenderUnit());
            if (stake > bestStake) {
                bestStake = stake;
                best = i;
            }
        }
        if (best < 0) {
            return List.of();
        }
        Skirmish sk = battle.skirmishes().get(best);
        UnitId front = side == BattleSide.ATTACKER ? sk.attackerUnit() : sk.defenderUnit();
        Map<Double, Command> byValue = new HashMap<>();
        List<Command> out = new ArrayList<>();
        for (Command c : input.legal()) {
            if (c instanceof Command.PlaceStandardCard p && p.skirmishIndex() == best) {
                double value = BattlePolicy.standardValue(b, p.card(), front);
                if (byValue.putIfAbsent(value, c) == null) {
                    out.add(c);
                }
            } else if (c instanceof Command.PlaceCombatCardFromDeck d && d.skirmishIndex() == best) {
                out.add(BattlePolicy.adaptive(input.legal(), best).orElse(c));
            }
        }
        return out;
    }
}
