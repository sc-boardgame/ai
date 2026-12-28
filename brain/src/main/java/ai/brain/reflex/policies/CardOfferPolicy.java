package ai.brain.reflex.policies;

import ai.brain.belief.ThreatMap;
import ai.brain.board.Board;
import ai.brain.reflex.Policy;
import ai.brain.reflex.Situation;
import ai.brain.seat.Candidate;
import ai.brain.seat.Decision;
import ai.brain.seat.SeatMemory;
import engine.catalog.Ability;
import engine.catalog.CardDef;
import engine.catalog.TechnologyOutcome;
import engine.catalog.UnitDefId;
import engine.command.Command;
import engine.state.CardId;
import engine.state.HeroRetaliationTarget;
import engine.state.OrderType;
import engine.state.PlanetId;
import engine.state.Unit;
import engine.state.UnitId;
import engine.state.UnitLocation;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * What a card in play offers when its moment comes, outside battles: a reaction to a revealed
 * Mobilize, a hero's coming, going and return, the Warp Gate. Each may be declined, and without
 * this policy each would be.
 */
public final class CardOfferPolicy implements Policy {

    public static final String NAME = "reflex.offer";

    @Override
    public Optional<Decision> decide(Situation s) {
        return switch (s.cluster()) {
            case EXECUTION_REVEAL_REACTION -> reaction(s);
            case REGROUPING_CHOICE -> leadershipOffer(s);
            case HERO_RETALIATION -> retaliation(s);
            default -> Optional.empty();
        };
    }

    /**
     * Somebody's Mobilize lies open. Maelstrom is for an attack on Dark Archons that could succeed;
     * the units on Conclave Fleet land where an enemy's Mobilize threatens a base of ours, or on the
     * planet our own goes to, and otherwise stay out of reach.
     */
    private static Optional<Decision> reaction(Situation s) {
        Board b = s.board();
        SeatMemory.RevealedOrder order = s.memory().lastRevealed().filter(o -> o.type() == OrderType.MOBILIZE).orElse(null);
        if (order == null) {
            return Optional.empty();
        }
        boolean ours = b.friendly(order.owner());
        double coming = ThreatMap.forPlayer(b, b.me()).at(order.planet()).strength();
        for (Command.UseMaelstromReaction c : s.offered(Command.UseMaelstromReaction.class)) {
            boolean threatened = shielded(b, c.card(), order.planet()).stream().anyMatch(a -> coming >= SERIOUS * b.unitsOf(b.me(), order.planet(), a)
                    .stream().mapToDouble(u -> b.strength(u.id())).sum());
            if (!ours && coming > 0 && threatened) {
                return Optional.of(s.decide(c, NAME));
            }
        }
        return s.offered(Command.UseConclaveFleetReaction.class).stream()
                .filter(c -> c.planet().equals(order.planet()) && (ours || coming > 0)).findFirst().map(c -> s.decide(c, NAME));
    }

    /** An attack with this share of the defenders' strength may well take the area. */
    private static final double SERIOUS = 0.7;

    /** The areas of {@code planet} that Maelstrom would close to the enemy: those with the unit the card names. */
    public static List<Integer> shielded(Board b, CardId card, PlanetId planet) {
        Set<UnitDefId> named = b.catalog().cards().get(card) instanceof CardDef.TechnologyCard t
                && t.outcome() instanceof TechnologyOutcome.PermanentPlayAreaEffect effect
                ? effect.abilities().stream().filter(Ability.BlocksOpposingMobilizeIntoOwnUnitAreas.class::isInstance)
                        .map(a -> ((Ability.BlocksOpposingMobilizeIntoOwnUnitAreas) a).requiredUnit()).collect(Collectors.toSet())
                : Set.of();
        return b.unitsOf(b.me(), planet).stream().filter((Unit u) -> named.contains(u.id().type())).map(b::areaIndexOf).distinct().sorted().toList();
    }

    /**
     * What a Leadership card offers during the Regrouping Phase: a hero goes where he is needed most,
     * Sarah Kerrigan's free technology is taken, Torrasque comes back, and the units at the Warp Gate
     * move when another area is worth more than the one they leave.
     */
    private static Optional<Decision> leadershipOffer(Situation s) {
        Board b = s.board();
        ThreatMap threats = ThreatMap.forPlayer(b, b.me());
        List<Candidate> candidates = new ArrayList<>();
        for (Command c : s.input().legal()) {
            switch (c) {
                case Command.ResearchFreeHeroTechnology t -> candidates.add(new Candidate(t, 1));
                case Command.PlaceHero h -> candidates.add(new Candidate(h, heroValue(b, threats, h.planet(), h.areaIndex(), h.destroyedForFigure())));
                case Command.RespawnHero h -> candidates.add(new Candidate(h, heroValue(b, threats, h.planet(), h.areaIndex(), h.destroyedForFigure())));
                case Command.UseWarpGateRelocation w -> candidates.add(new Candidate(w, warpValue(b, threats, w)));
                case Command.DeclineHeroRespawn d -> candidates.add(new Candidate(d, 0));
                case Command.DeclineWarpGateRelocation d -> candidates.add(new Candidate(d, WARP_WORTH));
                default -> { }
            }
        }
        return candidates.stream().max(Comparator.comparingDouble(Candidate::score)).map(best -> s.decide(best.command(), NAME, candidates));
    }

    /** What moving the units at the Warp Gate has to gain, so that they do not wander for nothing. */
    private static final double WARP_WORTH = 2;

    /** The hero for the unit destroyed to make room, better on a planet worth holding and best where an enemy may come. */
    private static double heroValue(Board b, ThreatMap threats, PlanetId planet, int area, Optional<UnitId> destroyed) {
        return HERO_WORTH - destroyed.map(b::strength).orElse(0.0) + (threats.at(planet).units() > 0 ? 2 : 0) + b.areaValue(planet, area) * 0.2;
    }

    /** A hero is worth more than any one unit he replaces. */
    private static final double HERO_WORTH = 10;

    /** What the units at the Warp Gate add there, less what they are worth where they are: all of them go. */
    static double warpValue(Board b, ThreatMap threats, Command.UseWarpGateRelocation w) {
        Unit first = b.state().units().get(w.units().iterator().next());
        double moved = w.units().stream().mapToDouble(b::strength).sum();
        double there = b.unitsOf(b.me(), w.planet(), w.areaIndex()).stream().mapToDouble(u -> b.strength(u.id())).sum();
        return holding(b, threats, w.planet(), w.areaIndex(), there + moved) - holding(b, threats, w.planet(), w.areaIndex(), there)
                - holding(b, threats, ((UnitLocation.InArea) first.location()).planet(), b.areaIndexOf(first), moved);
    }

    /** What units of this strength are worth in an area: they guard a base of ours, or hold the area if no enemy can drive them out. */
    private static double holding(Board b, ThreatMap threats, PlanetId planet, int area, double strength) {
        double enemies = threats.at(planet).strength();
        if (b.baseIn(planet, area).filter(x -> x.id().owner().equals(b.me())).isPresent()) {
            return enemies == 0 ? 0 : BASE_WORTH * Math.min(1, strength / enemies);
        }
        return strength == 0 || strength < enemies ? 0 : b.standingWorth(planet, area);
    }

    /** What guarding a base that an enemy can reach is worth beside the values of areas. */
    private static final double BASE_WORTH = 5;

    /** Gantrithor's last act: a base is worth more than nearly any unit. */
    private static Optional<Decision> retaliation(Situation s) {
        Board b = s.board();
        List<Candidate> candidates = s.offered(Command.ChooseHeroRetaliationTarget.class).stream()
                .map(c -> new Candidate(c, switch (c.target()) {
                    case HeroRetaliationTarget.DestroyBase x -> 8;
                    case HeroRetaliationTarget.DestroyInstallation x -> 5;
                    case HeroRetaliationTarget.DestroyUnit x -> b.strength(x.unit());
                })).toList();
        return candidates.stream().max(Comparator.comparingDouble(Candidate::score)).map(best -> s.decide(best.command(), NAME, candidates));
    }
}
