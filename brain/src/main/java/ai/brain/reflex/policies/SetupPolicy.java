package ai.brain.reflex.policies;

import ai.brain.board.Board;
import ai.brain.reflex.Policy;
import ai.brain.reflex.Situation;
import ai.brain.seat.Candidate;
import ai.brain.seat.Decision;
import engine.catalog.LeadershipCardDef;
import engine.catalog.UnitDefId;
import engine.command.Command;
import engine.query.ScenarioQuery;
import engine.query.VariantQuery;
import engine.state.Planet;
import engine.state.PlanetId;
import engine.state.PlayerId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Setup and galaxy decisions ({@code SET-BG-*}, {@code GAL-BG-*}, docs/architecture.md §5.3 "Setup"
 * row): candidates are scored by galaxy geometry — planet worth, distance from enemy bases, room in
 * the base area, area coverage of the starting forces — never scanned blindly.
 */
public final class SetupPolicy implements Policy {

    public static final String NAME = "reflex.setup";

    @Override
    public Optional<Decision> decide(Situation s) {
        return switch (s.cluster()) {
            case SETUP_CHOOSE_FACTION -> {
                List<Command.ChooseFaction> offered = s.offered(Command.ChooseFaction.class);
                Optional<Command.ChooseFaction> pinned = s.profile().faction()
                        .flatMap(f -> offered.stream().filter(c -> c.faction() == f).findFirst());
                yield Optional.of(s.decide(pinned.orElseGet(() -> s.rng().pick(offered)), NAME));
            }
            case SETUP_CHOOSE_LEADERSHIP, REGROUPING_LEADERSHIP -> leadership(s);
            case SETUP_PLACE_PLANET -> placePlanet(s);
            case SETUP_PLACE_BASE -> placeBase(s);
            case SETUP_PLACE_Z_AXIS_ROUTE -> zAxis(s);
            case SETUP_PLACE_STARTING_FORCES -> startingForces(s);
            case SETUP_PLACE_INSTALLATION -> installation(s);
            default -> Optional.empty();
        };
    }

    /**
     * {@code LEAD-BW-020}: a Special-Victory doctrine takes the Special Victory card
     * ({@code WIN-BW-045}); otherwise the card that brings the most starting strength. A held
     * Subtle Planning card (BW11) is always spent when offered: this step is its only use, and the
     * deferred choice is made from the same offering on a board where every other player's card
     * has already been revealed and resolved.
     */
    private Optional<Decision> leadership(Situation s) {
        List<Command.ChooseLeadershipCard> offered = s.offered(Command.ChooseLeadershipCard.class);
        if (offered.isEmpty()) {
            return Optional.empty();
        }
        Optional<Command.UseSubtlePlanning> defer = s.offered(Command.UseSubtlePlanning.class).stream().findFirst();
        if (defer.isPresent()) {
            List<Candidate> candidates = new ArrayList<>();
            candidates.add(new Candidate(defer.get(), 1.0));
            offered.forEach(c -> candidates.add(new Candidate(c, 0.0)));
            return Optional.of(s.decide(defer.get(), NAME, candidates));
        }
        Board b = s.board();
        List<Candidate> candidates = new ArrayList<>();
        for (Command.ChooseLeadershipCard c : offered) {
            LeadershipCardDef def = b.catalog().leadershipCards().get(c.card());
            double score = 0;
            if (def != null) {
                for (UnitDefId u : def.startingUnits()) {
                    score += b.strength(b.def(u));
                }
                score += def.startingWorkers() * 0.5 + def.startingTransports();
                if (def.specialVictoryTrait() && !VariantQuery.galacticConquest(b.state())
                        && s.profile().doctrine() == ai.brain.profile.Doctrine.SPECIAL_VICTORY_RUSH) {
                    score += 10;
                }
                if (def.heroTrait()) {
                    score += 2;
                }
            }
            candidates.add(new Candidate(c, score));
        }
        return Optional.of(s.choose(candidates, s.profile().temperature().strategic(), NAME));
    }

    /** {@code GAL-BG-030}…{@code 060}: the better planet first, attached away from enemy bases, near our own. */
    private Optional<Decision> placePlanet(Situation s) {
        Board b = s.board();
        List<Candidate> candidates = new ArrayList<>();
        for (Command.PlacePlanet c : s.offered(Command.PlacePlanet.class)) {
            double score = bookValue(s, b, c.planet());
            if (c.attachment().isPresent()) {
                PlanetId existing = c.attachment().get().existingPlanet();
                if (b.hasEnemyBaseOn(existing)) {
                    score -= 6;
                }
                if (b.baseOf(b.me(), existing).isPresent()) {
                    score += 3;
                }
                // Other players' units nearby are a threat to a fresh base.
                score -= b.enemyUnitsOn(existing).size() * 0.5;
            }
            candidates.add(new Candidate(c, score));
        }
        if (candidates.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(s.choose(candidates, s.profile().temperature().strategic(), NAME));
    }

    /** Opening-book worth of a planet for the seat's faction. */
    static double bookValue(Situation s, Board b, engine.state.PlanetId planet) {
        ai.brain.profile.OpeningBook.Weights w = ai.brain.profile.OpeningBook.bundled().forFaction(b.faction(b.me()));
        double v = 0;
        for (int a = 0; a < b.areaCount(planet); a++) {
            v += bookAreaValue(w, b, planet, a);
        }
        return v;
    }

    static double bookAreaValue(ai.brain.profile.OpeningBook.Weights w, Board b, engine.state.PlanetId planet, int area) {
        double v = b.area(planet, area).conquestPoints() * w.conquest() * b.conquestPointValue() / 8.0;
        var res = b.resourceOf(planet, area);
        if (res.isPresent()) {
            v += res.get().capacity() * (res.get().type() == engine.catalog.ResourceType.GAS ? w.gas() : w.minerals());
        }
        return v;
    }

    /**
     * {@code GAL-BG-030}/{@code 040}/{@code 080}: place the base on the just-placed planet only if
     * it is at least as good as the planet still in hand (declining forces the second planet).
     */
    private Optional<Decision> placeBase(Situation s) {
        Board b = s.board();
        List<Command.PlaceBase> places = s.offered(Command.PlaceBase.class);
        List<Command.DeclineBasePlacement> declines = s.offered(Command.DeclineBasePlacement.class);
        if (places.isEmpty()) {
            return declines.isEmpty() ? Optional.empty() : Optional.of(s.decide(declines.get(0), NAME));
        }
        PlanetId here = places.get(0).planet();
        double hereValue = bookValue(s, b, here);
        double inHandValue = -1;
        for (Planet p : b.state().planets().values()) {
            if (p.inPlayerHand().filter(b.me()::equals).isPresent()) {
                inHandValue = Math.max(inHandValue, bookValue(s, b, p.id()));
            }
        }
        if (!declines.isEmpty() && inHandValue > hereValue) {
            return Optional.of(s.decide(declines.get(0), NAME));
        }
        ai.brain.profile.OpeningBook.Weights w = ai.brain.profile.OpeningBook.bundled().forFaction(b.faction(b.me()));
        List<Candidate> candidates = new ArrayList<>();
        for (Command.PlaceBase c : places) {
            double score = bookAreaValue(w, b, c.planet(), c.areaIndex()) + b.area(c.planet(), c.areaIndex()).unitLimit() * w.unitLimit();
            candidates.add(new Candidate(c, score));
        }
        return Optional.of(s.choose(candidates, s.profile().temperature().strategic(), NAME));
    }

    /** {@code GAL-BG-100}: a z-axis route that gives our base planet reach without handing enemies a road in. */
    private Optional<Decision> zAxis(Situation s) {
        Board b = s.board();
        Optional<PlanetId> home = b.basesOf(b.me()).stream().map(base -> base.planet()).findFirst();
        List<Candidate> candidates = new ArrayList<>();
        for (Command.PlaceZAxisRoute c : s.offered(Command.PlaceZAxisRoute.class)) {
            PlanetId major = c.majorEnd().planet();
            PlanetId minor = c.minorEnd().planet();
            double score = 0;
            boolean touchesHome = home.isPresent() && (major.equals(home.get()) || minor.equals(home.get()));
            if (touchesHome) {
                PlanetId other = major.equals(home.get()) ? minor : major;
                score += 3 + b.planetValue(other) * 0.3;
                if (b.hasEnemyBaseOn(other)) {
                    score -= 6;
                }
            } else {
                // Connecting two enemy planets to each other is neutral; connecting an enemy base to
                // our planets' neighbourhood is mildly bad.
                if (b.hasEnemyBaseOn(major) || b.hasEnemyBaseOn(minor)) {
                    score -= 1;
                }
            }
            candidates.add(new Candidate(c, score));
        }
        if (candidates.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(s.choose(candidates, s.profile().temperature().strategic(), NAME));
    }

    /**
     * {@code GAL-BG-140}/{@code GAL-BW-145}/{@code GAL-BG-160}: spread starting units over the base
     * planet's valuable areas ({@code CORE-BG-030} control needs presence) while keeping the base
     * area garrisoned; the transport goes toward the best adjacent planet.
     */
    private Optional<Decision> startingForces(Situation s) {
        Board b = s.board();
        List<Command.PlaceStartingForces> offered = s.offered(Command.PlaceStartingForces.class);
        if (offered.isEmpty()) {
            return Optional.empty();
        }
        PlanetId home = ScenarioQuery.currentStartingForce(b.state()).map(f -> f.force().planet())
                .or(() -> b.basesOf(b.me()).stream().map(base -> base.planet()).findFirst()).orElse(null);
        int baseArea = home == null ? -1 : b.baseOf(b.me(), home).map(base -> base.areaIndex()).orElse(-1);
        Map<engine.state.RouteId, Double> routeScore = new HashMap<>();
        List<Candidate> candidates = new ArrayList<>();
        for (Command.PlaceStartingForces c : offered) {
            Map<Integer, Integer> perArea = new HashMap<>();
            for (int area : c.unitAreaIndexes()) {
                perArea.merge(area, 1, Integer::sum);
            }
            ai.brain.profile.OpeningBook.Weights w = ai.brain.profile.OpeningBook.bundled().forFaction(b.faction(b.me()));
            double score = 0;
            for (Map.Entry<Integer, Integer> e : perArea.entrySet()) {
                if (home != null) {
                    score += bookAreaValue(w, b, home, e.getKey()) * w.spread();
                }
                if (e.getKey() == baseArea) {
                    score += Math.min(e.getValue(), 2) * 2.0;
                }
            }
            if (baseArea >= 0 && !perArea.containsKey(baseArea)) {
                score -= 4;
            }
            score += c.transportRoute().map(route -> routeScore.computeIfAbsent(route, r -> transportRouteScore(b, home, r))).orElse(0.0);
            candidates.add(new Candidate(c, score));
        }
        return Optional.of(s.choose(candidates, s.profile().temperature().strategic(), NAME));
    }

    private static double transportRouteScore(Board b, PlanetId home, engine.state.RouteId route) {
        if (home == null) {
            return 0;
        }
        double best = 0;
        for (PlanetId p : b.routePlanets(route)) {
            if (!p.equals(home)) {
                double v = b.planetValue(p) * 0.2 - (b.hasEnemyBaseOn(p) ? 3 : 0);
                best = Math.max(best, v);
            }
        }
        return best;
    }

    private Optional<Decision> installation(Situation s) {
        Board b = s.board();
        List<Candidate> candidates = new ArrayList<>();
        for (Command.PlaceInstallation c : s.offered(Command.PlaceInstallation.class)) {
            double score = b.areaValue(c.planet(), c.areaIndex())
                    + (b.baseOf(b.me(), c.planet()).isPresent() ? 3 : 0)
                    - b.enemyUnitsOn(c.planet()).size();
            candidates.add(new Candidate(c, score));
        }
        if (candidates.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(s.choose(candidates, s.profile().temperature().strategic(), NAME));
    }

    static PlayerId owner(Board b) {
        return b.me();
    }
}
