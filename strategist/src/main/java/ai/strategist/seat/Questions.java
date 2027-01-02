package ai.strategist.seat;

import ai.api.SituationReport.Question;
import ai.brain.board.Board;
import ai.brain.plan.SpecialOrderBudget;
import ai.brain.reflex.CommandKinds;
import ai.brain.reflex.Situation;
import ai.brain.reflex.policies.BattlePolicy;
import ai.brain.reflex.policies.CardOfferPolicy;
import ai.brain.reflex.policies.PlanningPolicy;
import ai.brain.reflex.policies.RegroupingPolicy;
import ai.brain.router.Cluster;
import ai.brain.router.DecisionContext;
import ai.brain.seat.Candidate;
import ai.brain.seat.Decision;
import ai.brain.seat.PlacedOrder;
import ai.brain.seat.SeatMemory;
import engine.catalog.AreaDef;
import engine.catalog.AreaRestriction;
import engine.catalog.CardDef;
import engine.catalog.EventCardDef;
import engine.catalog.LeadershipCardDef;
import engine.catalog.LeadershipCardEffect;
import engine.catalog.UnitDef;
import engine.catalog.UnitDefId;
import engine.command.Command;
import engine.query.BattleQuery;
import engine.query.CombatCardQuery;
import engine.query.LeadershipChoiceQuery;
import engine.query.ScenarioQuery;
import engine.query.UnitQuery;
import engine.state.BattleSide;
import engine.state.CardId;
import engine.state.EventCardId;
import engine.state.Frame;
import engine.state.HeroRetaliationTarget;
import engine.state.LeadershipCardId;
import engine.state.OrderType;
import engine.state.PlanetId;
import engine.state.PlayerId;
import engine.state.RouteId;
import engine.state.Skirmish;
import engine.state.Transport;
import engine.state.Unit;
import engine.state.UnitId;
import engine.state.UnitLocation;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

/**
 * Puts a decision that a {@link ai.api.RoundPlan} does not cover — a battle, a Leadership card, a
 * starting position, the Event cards drawn and those in play — to the strategist as numbered options. A step of a battle
 * takes several commands and is one question: its options may include some the engine offers only
 * once an earlier one is taken, such as a reinforcement beside a card not yet placed.
 */
final class Questions {

    /** The question, and behind each of its options the commands that carry it out: alike ones share an option. */
    record Asked(Question question, List<List<Command>> options) {
    }

    /** With more options than this only those the fast layer ranks highest are shown. */
    private static final int MOST_SHOWN = 40;

    private final Board b;
    private final SeatMemory memory;
    private final Map<String, List<Command>> options = new LinkedHashMap<>();
    private final StringBuilder text = new StringBuilder();
    private int most = 1;

    private Questions(Situation s) {
        this.b = s.board();
        this.memory = s.memory();
    }

    /** Empty when the decision is not one to ask about, or there is only one thing to do. */
    static Optional<Asked> about(Situation s, Decision fast) {
        DecisionContext context = s.context();
        List<Command> legal = s.input().legal();
        Questions q = new Questions(s);
        Optional<Frame.BattleFrame> battle = context.frame(Frame.BattleFrame.class);
        switch (context.cluster()) {
            case BATTLE_START_ABILITIES -> q.start(battle.orElseThrow(), legal);
            case BATTLE_ARRANGEMENT -> q.arrangement(battle.orElseThrow(), legal);
            case BATTLE_SUPPORT -> q.support(battle.orElseThrow(), legal);
            case BATTLE_CARD_PLACEMENT -> q.cards(battle.orElseThrow(), legal);
            case BATTLE_RETREAT -> q.retreat(battle.orElseThrow(), legal);
            case PLANNING_CLOSE_CHOICE -> q.bonusOrder(legal);
            case EXECUTION_EXECUTE_OR_EVENT -> s.memory().revealed().ifPresent(o -> q.beforeOrder(o, legal));
            case EXECUTION_REVEAL_REACTION -> s.memory().lastRevealed().ifPresent(o -> q.reaction(o, legal));
            case REGROUPING_STRATEGY_CHOICE -> q.strategyCard(legal);
            case REGROUPING_CHOICE -> q.leadershipOffer(legal);
            case HERO_RETALIATION -> q.retaliation(legal);
            case REGROUPING_PLAY_EVENT_CARD -> q.eventCards(legal);
            case SETUP_CHOOSE_EVENT_CARDS -> q.scenarioCards(legal);
            case SETUP_CHOOSE_LEADERSHIP, REGROUPING_LEADERSHIP -> q.leadership(legal);
            case SETUP_PLACE_PLANET -> q.planet(legal);
            case SETUP_PLACE_BASE -> q.base(legal);
            case SETUP_PLACE_STARTING_FORCES -> q.startingForces(legal);
            default -> {
                return Optional.empty();
            }
        }
        return q.options.size() < 2 ? Optional.empty() : Optional.of(q.asked(context.cluster(), fast));
    }

    private Asked asked(Cluster cluster, Decision fast) {
        List<Map.Entry<String, List<Command>>> shown = new ArrayList<>(options.entrySet());
        if (shown.size() > MOST_SHOWN && cluster != Cluster.BATTLE_CARD_PLACEMENT && cluster != Cluster.BATTLE_ARRANGEMENT) {
            Map<Command, Double> scores = fast.candidates().stream()
                    .collect(Collectors.toMap(Candidate::command, Candidate::score, Math::max));
            shown.sort(java.util.Comparator.comparingDouble(e -> -e.getValue().stream()
                    .mapToDouble(c -> CommandKinds.preferenceOf(c) == CommandKinds.Preference.DECLINE ? Double.POSITIVE_INFINITY
                            : scores.getOrDefault(c, Double.NEGATIVE_INFINITY)).max().orElseThrow()));
            shown = shown.subList(0, MOST_SHOWN);
        }
        List<String> labels = new ArrayList<>();
        List<List<Command>> commands = new ArrayList<>();
        for (Map.Entry<String, List<Command>> e : shown) {
            boolean favourite = e.getValue().contains(fast.command());
            labels.add(e.getKey() + (favourite ? " (what the built-in search would take)" : ""));
            List<Command> alike = new ArrayList<>(e.getValue());
            if (favourite) {
                alike.remove(fast.command());
                alike.add(0, fast.command());
            }
            commands.add(alike);
        }
        return new Asked(new Question(text.toString().strip(), labels, most), commands);
    }

    private void option(String label, Command command) {
        options.computeIfAbsent(label, l -> new ArrayList<>()).add(command);
    }

    // ---- battles -------------------------------------------------------------------------------

    private boolean attacking(Frame.BattleFrame battle) {
        return battle.attacker().equals(b.me());
    }

    private void scene(Frame.BattleFrame battle) {
        boolean ours = attacking(battle);
        PlayerId other = ours ? battle.defender() : battle.attacker();
        text.append(ours ? "You attack " + other.leader() : other.leader() + " attacks you").append(" in area ").append(battle.areaIndex())
                .append(" of ").append(battle.planet().name()).append(".\n");
        text.append("Your units: ").append(units(battle, b.me())).append(".\nHis units: ").append(units(battle, other)).append(".\n");
    }

    private String units(Frame.BattleFrame battle, PlayerId player) {
        Map<String, Long> byKind = BattleQuery.unitsInContestedArea(b.state(), battle, player).stream()
                .collect(Collectors.groupingBy(this::unit, LinkedHashMap::new, Collectors.counting()));
        return byKind.entrySet().stream().map(e -> e.getValue() + " " + e.getKey()).collect(Collectors.joining(", "));
    }

    private String unit(UnitId id) {
        UnitDef d = b.def(id);
        return id.type().key() + " (" + d.type().name().toLowerCase() + ", hits " + (d.canTargetGround() ? "G" : "") + (d.canTargetFlying() ? "F" : "")
                + ", support " + d.supportValue() + (d.assist() ? ", assist" : "") + ")";
    }

    private String hits(UnitId ours, UnitId his) {
        boolean we = b.canTarget(b.def(ours), b.def(his));
        boolean he = b.canTarget(b.def(his), b.def(ours));
        return we && he ? "both can hit" : we ? "only you can hit" : he ? "only he can hit" : "neither can hit";
    }

    private void start(Frame.BattleFrame battle, List<Command> legal) {
        scene(battle);
        text.append("The battle begins. Which start-of-battle ability do you use, if any? ")
                .append("You may use one in this battle; a guard token does not count, and you are asked again after it.\n");
        for (Command c : legal) {
            switch (c) {
                case Command.UseStartOfBattleAbility x -> option(card(x.ability()) + paid(x.payment().toString()), x);
                case Command.UseConsume x -> option(card(x.ability()) + x.unitToDestroy().map(u -> ", destroying " + u.type().key()).orElse(""), x);
                case Command.UseEventCardStartOfBattleAbility x -> option(eventCard(x.card()), x);
                case Command.UseRetreatEventCard x -> option(eventCard(x.card()) + " Withdraw to area " + x.destAreaIndex(), x);
                case Command.UseGuardToken x -> option("Use the guard token: +2 health in every skirmish", x);
                case Command.UseHeroStartOfBattleAbility x -> option("Use your hero's ability. " + heroCard(x.hero()), x);
                case Command.PassStartOfBattleAbilities x -> option("Nothing more", x);
                default -> { }
            }
        }
    }

    /** Payments differ in what pays, which is the fast layer's business: one of each is enough. */
    private static String paid(String payment) {
        return payment.contains("[]") ? "" : " (paid with workers)";
    }

    private void arrangement(Frame.BattleFrame battle, List<Command> legal) {
        scene(battle);
        int ours = BattleQuery.unpairedUnits(b.state(), b.catalog(), battle, battle.attacker()).size();
        int his = BattleQuery.unpairedUnits(b.state(), b.catalog(), battle, battle.defender()).size();
        most = Math.min(ours, his);
        text.append("You pair the front lines: ").append(most).append(" skirmish").append(most == 1 ? "" : "es")
                .append(", every unit in at most one. Pick ").append(most).append("; for two pairs alike give the number twice. ")
                .append("Your units left over support skirmishes afterwards with their support value, and so do his.\n");
        for (Command c : legal) {
            if (c instanceof Command.PairSkirmish p) {
                option("your " + p.attackerUnit().type().key() + " against his " + p.defenderUnit().type().key() + " ("
                        + hits(p.attackerUnit(), p.defenderUnit()) + ")", p);
            }
        }
    }

    private void skirmishes(Frame.BattleFrame battle) {
        for (int i = 0; i < battle.skirmishes().size(); i++) {
            Skirmish sk = battle.skirmishes().get(i);
            UnitId ours = attacking(battle) ? sk.attackerUnit() : sk.defenderUnit();
            UnitId his = attacking(battle) ? sk.defenderUnit() : sk.attackerUnit();
            text.append("Skirmish ").append(i + 1).append(": your ").append(ours.type().key()).append(supporters(sk, true))
                    .append(" against his ").append(his.type().key()).append(supporters(sk, false)).append("; ").append(hits(ours, his)).append(".");
            BattleSide side = attacking(battle) ? BattleSide.DEFENDER : BattleSide.ATTACKER;
            if (sk.cardsOf(side).standard().isPresent() || sk.cardsOf(side).standardFromDeck()) {
                text.append(" He has played his cards here, face-down.");
            }
            text.append('\n');
        }
    }

    private String supporters(Skirmish sk, boolean ours) {
        String names = sk.supportingUnits().stream()
                .filter(u -> UnitQuery.controllerOf(b.state().units().get(u)).equals(b.me()) == ours)
                .map(u -> u.type().key() + " +" + b.def(u).supportValue()).sorted().collect(Collectors.joining(", "));
        return names.isEmpty() ? "" : " with support " + names;
    }

    private void support(Frame.BattleFrame battle, List<Command> legal) {
        scene(battle);
        skirmishes(battle);
        most = Math.max(1, BattleQuery.unassignedSupportCandidates(b.state(), battle, b.me()).size());
        text.append("You assign your ").append(most).append(" supporting unit").append(most == 1 ? "" : "s")
                .append(". Support adds its value to the attack, and only against a front-line unit the supporter can hit. ")
                .append("Pick a skirmish for each; the same number twice sends two alike.\n");
        for (Command c : legal) {
            if (c instanceof Command.AssignSupport a) {
                Skirmish sk = battle.skirmishes().get(a.skirmishIndex());
                UnitId his = attacking(battle) ? sk.defenderUnit() : sk.attackerUnit();
                option(a.supportingUnit().type().key() + " supports skirmish " + (a.skirmishIndex() + 1)
                        + (b.canTarget(b.def(a.supportingUnit()), b.def(his)) ? "" : " (cannot hit his front-line unit)"), a);
            } else if (c instanceof Command.UseDefensiveModule m) {
                option("Defensive module, once a battle: swap " + m.unitA().type().key() + " and " + m.unitB().type().key(), m);
            }
        }
    }

    private void cards(Frame.BattleFrame battle, List<Command> legal) {
        scene(battle);
        skirmishes(battle);
        BattleSide side = BattlePolicy.sideOf(b, battle);
        text.append("You play your cards face-down. Every skirmish needs one standard card, from your hand or blind from the top of your deck, ")
                .append("and may get one reinforcement beside a card from your hand. A front-line unit is destroyed when the other side's ")
                .append("attack reaches its health and can hit it. Pick the standard card of every skirmish first, then any reinforcement. ")
                .append("Cards you keep are there for the next battle.\n");
        if (IntStream.range(0, battle.skirmishes().size()).anyMatch(i -> mindControlled(battle, side, i))) {
            text.append("A mind-controlled unit fights with the top card of its original owner's deck, and may still get a reinforcement of yours.\n");
        }
        List<Integer> placeable = new ArrayList<>();
        for (Command c : legal) {
            if (c instanceof Command.PlaceStandardCard p) {
                UnitId front = front(battle, side, p.skirmishIndex());
                CardDef.CombatCard.Standard st = CombatCardQuery.asStandard(b.catalog(), p.card()).orElseThrow();
                boolean match = st.matchingUnits().matches(b.def(front), b.state().units().get(front));
                option("skirmish " + (p.skirmishIndex() + 1) + ": " + st.printedName() + " [c" + p.card().index() + "] for "
                        + (match ? st.majorAttack() + "/" + st.majorHealth() + ", its icon matches" : st.minorAttack() + "/" + st.minorHealth()), p);
            } else if (c instanceof Command.PlaceCombatCardFromDeck d) {
                Optional<Command> two = BattlePolicy.adaptive(legal, d.skirmishIndex());
                option("skirmish " + (d.skirmishIndex() + 1) + (two.isPresent() ? ": the better one of the top two cards of your deck, unseen (Adaptive Strategy)"
                        : ": the top card of " + (mindControlled(battle, side, d.skirmishIndex())
                                ? "the deck this mind-controlled unit came from" : "your deck") + ", unseen"), two.orElse(d));
            } else {
                continue;
            }
            int index = c instanceof Command.PlaceStandardCard p ? p.skirmishIndex() : ((Command.PlaceCombatCardFromDeck) c).skirmishIndex();
            if (!placeable.contains(index)) {
                placeable.add(index);
            }
        }
        most = Math.max(1, 2 * placeable.size());
        if (options.isEmpty()) {
            return;
        }
        for (int i : placeable) {
            UnitId front = front(battle, side, i);
            Skirmish sk = battle.skirmishes().get(i);
            for (CardId id : b.mine().hand().stream().sorted(java.util.Comparator.comparingInt(CardId::index)).toList()) {
                CombatCardQuery.asReinforcement(b.catalog(), id).ifPresent(r -> {
                    boolean applies = Stream.concat(Stream.of(front), r.matchesSupportUnits() ? sk.supportingUnits().stream() : Stream.empty())
                            .anyMatch(u -> r.matchingUnits().matches(b.def(u), b.state().units().get(u)));
                    if (applies) {
                        option("skirmish " + (i + 1) + ": reinforcement " + r.printedName() + " [c" + id.index() + "]: " + line(r.cardText()),
                                new Command.PlaceReinforcementCard(b.me(), battle.order(), i, id));
                    }
                });
            }
        }
    }

    private boolean mindControlled(Frame.BattleFrame battle, BattleSide side, int skirmish) {
        Unit unit = b.state().units().get(front(battle, side, skirmish));
        return unit != null && unit.mindControlledBy().isPresent();
    }

    private static UnitId front(Frame.BattleFrame battle, BattleSide side, int skirmish) {
        Skirmish sk = battle.skirmishes().get(skirmish);
        return side == BattleSide.ATTACKER ? sk.attackerUnit() : sk.defenderUnit();
    }

    private void retreat(Frame.BattleFrame battle, List<Command> legal) {
        String area = " area " + battle.areaIndex() + " of " + battle.planet().name();
        if (battle.pendingExcessUnitLoss().isPresent()) {
            text.append("You hold").append(area)
                    .append(" with more units than it holds, and the rest cannot leave. Which of them are destroyed?\n");
            for (Command c : legal) {
                if (c instanceof Command.DestroyExcessUnits d) {
                    option(d.units().stream().map(this::nameWithHero).sorted().collect(Collectors.joining(", ")), d);
                }
            }
            return;
        }
        // BTL-BG-260: who takes an area with more units than it holds keeps only as many as fit.
        boolean won = attacking(battle) && b.enemyUnitsIn(battle.planet(), battle.areaIndex()).isEmpty();
        text.append(won ? "You took" + area + " with more units than it holds. Which of them leave, and where do they go?\n"
                : (attacking(battle) ? "Your attack on" + area + " failed" : "He took" + area) + ", and your surviving units have to leave. Where do they go?\n");
        for (Command c : legal) {
            if (c instanceof Command.Retreat r) {
                PlanetId planet = r.route().flatMap(x -> b.routePlanets(x).stream().filter(p -> !p.equals(battle.planet())).findFirst())
                        .orElse(battle.planet());
                List<UnitId> saved = b.retreatSurvivors(planet, r.destAreaIndex(), r.units());
                List<String> lost = r.units().stream().filter(u -> !saved.contains(u)).map(u -> u.type().key()).toList();
                option(names(r.units()) + " to " + planet.name() + "/" + r.destAreaIndex()
                        + (lost.isEmpty() ? "" : "; no room, so these are destroyed: " + String.join(", ", lost)), r);
            }
        }
    }

    private String nameWithHero(UnitId unit) {
        return unit.type().key() + (b.state().units().get(unit).heroFrom().isPresent() ? " (hero)" : "");
    }

    private static String names(List<UnitId> units) {
        return units.stream().map(u -> u.type().key()).sorted().collect(Collectors.joining(", "));
    }

    // ---- cards ---------------------------------------------------------------------------------

    private void eventCards(List<Command> legal) {
        text.append("The Regrouping Phase: you execute one of the Event cards you drew; the others are discarded. Which one, and how?\n");
        legal.stream().flatMap(c -> c instanceof Command.PlayEventCard p ? p.cards().stream()
                : c instanceof Command.ResolveDrawnEventCard r ? Stream.of(r.card()) : Stream.empty()).distinct()
                .forEach(id -> text.append(eventCard(id)).append('\n'));
        for (Command c : legal) {
            switch (c) {
                case Command.PlayEventCard p -> option(p.cards().stream().map(this::eventCardName).collect(Collectors.joining(" and "))
                        + resolutions(p.resolutions().values()), p);
                case Command.ResolveDrawnEventCard r -> option(eventCardName(r.card()) + resolutions(r.resolutions().values()), r);
                case Command.DeclineEventCards d -> option("Execute none", d);
                default -> { }
            }
        }
    }

    /** Preemptive Action and Unexpected Action: one more order as the Planning Phase begins or ends. */
    private void bonusOrder(List<Command> legal) {
        for (Command c : legal) {
            Optional<Command.PlaceOrder> order = PlanningPolicy.bonusOrder(c);
            // A gold token that would be spent for nothing is no option of its own (SPO-BW-035/037).
            if (order.isPresent() && (!order.get().special() || SpecialOrderBudget.placementAdjustment(b, memory, order.get()) > 0)) {
                option(order.get().type() + (order.get().special() ? " (gold)" : "") + " on " + order.get().planet().name(), c);
            } else if (c instanceof Command.UsePreemptiveAction || c instanceof Command.UseUnexpectedAction) {
                continue;
            } else if (c instanceof Command.DeclinePreemptiveAction) {
                text.append("The Planning Phase begins, and Preemptive Action lies in play in front of you. You may discard it now to place one ")
                        .append("extra order before your usual ones. It lies under every token placed on that planet later, so it is executed after them.\n");
                option("None now: keep the card for a later round", c);
            } else if (c instanceof Command.DeclineUnexpectedAction) {
                text.append("Every order of the round is placed, and Unexpected Action lies in play in front of you. You may discard it now to place ")
                        .append("one extra order. It lies on top of the stack on that planet, so it is executed before everything under it.\n");
                option("None now: keep the card for a later round", c);
            }
        }
        text.append("The extra order comes on top of your plan for the round, which you can adapt to it afterwards. It needs units or free workers ")
                .append("that the other orders leave. Which one do you place, if any?\n");
    }

    /** Double Time and Desperate Measures, before the revealed order is executed. The option without a command goes on without a card. */
    private void beforeOrder(PlacedOrder order, List<Command> legal) {
        text.append("You revealed your ").append(order.type()).append(order.special() ? " (gold)" : "").append(" on ").append(order.planet().name())
                .append(". Do you use an Event card in play in front of you before it is executed? It is discarded then; kept, it stays for later.\n");
        for (Command c : legal) {
            if (c instanceof Command.UseDoubleTime x && order.type() != OrderType.MOBILIZE && b.workersAtWork() > 0) {
                text.append("Without Double Time you have ").append(b.mine().workerPool().available()).append(" free workers to pay with.\n");
                option(eventCard(x.card()) + " You get " + b.workersAtWork() + " workers back", x);
            } else if (c instanceof Command.UseDesperateMeasures x && !b.controlsStrategicAreaOn(b.me(), order.planet())) {
                text.append(legal.stream().anyMatch(e -> e instanceof Command.ExecuteOrder)
                        ? "Your Special Order Pool has room for " + b.specialOrderPoolRoom() + " more, so the order can be executed without Desperate Measures too.\n"
                        : "Your Special Order Pool has no room for the order, so it cannot be executed the usual way without Desperate Measures.\n");
                option(eventCard(x.card()), x);
            }
        }
        if (!options.isEmpty()) {
            options.put("No card now", List.of());
        }
    }

    /** What the Strategy card in play offers as the Regrouping Phase begins. */
    private void strategyCard(List<Command> legal) {
        text.append("The Regrouping Phase begins. Your Strategy card stays in play and offers this again each round. Do you use it now?\n");
        for (Command c : legal) {
            switch (c) {
                case Command.UseIndustrialStrategy x -> option(eventCard(x.card()) + " Pay and gain it; the workers come back this phase", x);
                case Command.UseProgressiveStrategy x -> option(eventCard(x.card()) + " Draw it", x);
                case Command.UseSpecializedStrategy x -> {
                    text.append(eventCard(x.card())).append(" The best ones to be had:\n");
                    RegroupingPolicy.recoveries(b, x).forEach(r -> option("Take " + r.cards().stream().map(this::combatCard).sorted()
                            .collect(Collectors.joining(" and ")), r));
                }
                case Command.DeclineStrategyChoice x -> option("Not this round", x);
                default -> { }
            }
        }
    }

    /** Maelstrom and Conclave Fleet, as somebody's Mobilize is revealed. */
    private void reaction(SeatMemory.RevealedOrder order, List<Command> legal) {
        text.append(order.owner().equals(b.me()) ? "You reveal your" : order.owner().leader() + " reveals his").append(" MOBILIZE on ")
                .append(order.planet().name()).append("; no unit has moved yet. Do you react?\n");
        for (Command c : legal) {
            switch (c) {
                case Command.UseMaelstromReaction x -> {
                    List<Integer> areas = CardOfferPolicy.shielded(b, x.card(), order.planet());
                    if (!areas.isEmpty()) {
                        option(card(x.card()) + " It would close area " + areas.stream().map(String::valueOf).collect(Collectors.joining(" and "))
                                + " of " + order.planet().name() + " to him for this order", x);
                    }
                }
                case Command.UseConclaveFleetReaction x -> option("Land " + names(List.copyOf(x.units())) + " from Conclave Fleet at your base in "
                        + x.planet().name() + "/" + x.areaIndex(), x);
                case Command.DeclineOrderRevealReaction x -> option("Do nothing now", x);
                default -> { }
            }
        }
    }

    /** What a Leadership card in play offers as the Regrouping Phase ends: the Warp Gate, Torrasque, Sarah Kerrigan's technology. */
    private void leadershipOffer(List<Command> legal) {
        if (legal.stream().anyMatch(c -> c instanceof Command.PlaceHero)) {
            text.append("You place the hero of your new Leadership card in a friendly area. Where?\n");
        }
        for (Command c : legal) {
            switch (c) {
                case Command.PlaceHero x -> hero(x, x.planet(), x.areaIndex(), x.destroyedForFigure());
                case Command.UseWarpGateRelocation x -> option("Move them to " + x.planet().name() + "/" + area(x.planet(), x.areaIndex())
                        + occupants(x.planet(), x.areaIndex()), x);
                case Command.DeclineWarpGateRelocation x -> {
                    text.append("The Regrouping Phase ends. ").append(gate(legal)).append(" may move, all together, to one friendly or empty area on any ")
                            .append("planet, without a transport. The gate stays where it is. Do they?\n");
                    option("They stay", x);
                }
                case Command.RespawnHero x -> hero(x, x.planet(), x.areaIndex(), x.destroyedForFigure());
                case Command.DeclineHeroRespawn x -> {
                    text.append("The Regrouping Phase ends, and your fallen hero may return to the board for free. Where?\n");
                    option("Not this round", x);
                }
                case Command.ResearchFreeHeroTechnology x -> option("Take them", x);
                case Command.DeclineFreeHeroTechnology x -> {
                    text.append("Your hero is on the board, and you may research the technology made for it for free: ");
                    text.append(freeTechnology());
                    text.append(" The cards join your Combat deck.\n");
                    option("Leave them", x);
                }
                default -> { }
            }
        }
    }

    private void hero(Command c, PlanetId planet, int areaIndex, Optional<UnitId> destroyed) {
        option("At " + planet.name() + "/" + area(planet, areaIndex) + occupants(planet, areaIndex)
                + destroyed.map(u -> "; your " + u.type().key() + where(u) + " is destroyed for it").orElse(""), c);
    }

    /** The units at the Warp Gate, which every move offered takes along. */
    private String gate(List<Command> legal) {
        return legal.stream().flatMap(c -> c instanceof Command.UseWarpGateRelocation w ? Stream.of(List.copyOf(w.units())) : Stream.empty())
                .findFirst().map(units -> "Your units at the Warp Gate" + where(units.get(0)) + " (" + names(units) + ")").orElse("Your units at the Warp Gate");
    }

    /** Gantrithor, destroyed, takes something of an enemy's along. */
    private void retaliation(List<Command> legal) {
        text.append("Your hero is destroyed, and you may destroy one enemy unit, base or installation on the same planet. Which?\n");
        for (Command c : legal) {
            if (c instanceof Command.ChooseHeroRetaliationTarget x) {
                option(switch (x.target()) {
                    case HeroRetaliationTarget.DestroyUnit t -> t.unit().owner().leader() + "'s " + t.unit().type().key() + where(t.unit());
                    case HeroRetaliationTarget.DestroyBase t -> t.base().owner().leader() + "'s base in area " + b.state().bases().get(t.base()).areaIndex();
                    case HeroRetaliationTarget.DestroyInstallation t -> t.installation().owner().leader() + "'s " + t.installation().type().key();
                }, x);
            } else if (c instanceof Command.DeclineHeroRetaliation) {
                option("None", c);
            }
        }
    }

    private String freeTechnology() {
        Optional<String> name = LeadershipChoiceQuery.heroCardWhere(b.state(), b.catalog(), b.me(), g -> g.freeResearchTechName().isPresent())
                .flatMap(id -> LeadershipChoiceQuery.heroGrant(b.catalog(), id)).flatMap(LeadershipCardEffect.GrantsHero::freeResearchTechName);
        return b.catalog().cards().values().stream()
                .filter(d -> d instanceof CardDef.TechnologyCard t && name.filter(t.techName()::equals).isPresent())
                .findFirst().map(d -> card(d.id())).orElse("");
    }

    private String occupants(PlanetId p, int a) {
        List<UnitId> there = b.unitsOf(b.me(), p, a).stream().map(Unit::id).toList();
        return (b.baseIn(p, a).filter(x -> x.id().owner().equals(b.me())).isPresent() ? ", your base" : "")
                + (there.isEmpty() ? "" : ", beside your " + names(there));
    }

    private String where(UnitId unit) {
        Unit u = b.state().units().get(unit);
        return u.location() instanceof UnitLocation.InArea at ? " in " + at.planet().name() + "/" + at.areaIndex() : "";
    }

    private String combatCard(CardId id) {
        return CombatCardQuery.asStandard(b.catalog(), id).map(st -> st.printedName() + " (" + st.majorAttack() + "/" + st.majorHealth() + ", else "
                + st.minorAttack() + "/" + st.minorHealth() + ")").orElseGet(() -> card(id));
    }

    private void scenarioCards(List<Command> legal) {
        text.append("Setup: you take four of these six Event cards for the whole game; the other two are out. You play one of them each round, ")
                .append("the Stage I cards before the Stage II cards.\n");
        legal.stream().flatMap(c -> c instanceof Command.ChooseScenarioEventCards x ? x.cards().stream() : Stream.empty()).distinct()
                .forEach(id -> text.append("Stage ").append(b.catalog().eventCards().get(id).stage()).append(", ").append(eventCard(id)).append('\n'));
        for (Command c : legal) {
            if (c instanceof Command.ChooseScenarioEventCards x) {
                option(x.cards().stream().map(id -> eventCardName(id) + " (" + b.catalog().eventCards().get(id).stage() + ")").sorted()
                        .collect(Collectors.joining(", ")), x);
            }
        }
    }

    private void leadership(List<Command> legal) {
        text.append("You choose a Leadership card. It shapes the whole game: what it gives now, and what it does every round.\n");
        legal.stream().flatMap(c -> c instanceof Command.ChooseLeadershipCard l ? Stream.of(l.card()) : Stream.empty()).distinct()
                .forEach(id -> text.append(leadershipCard(id)).append('\n'));
        for (Command c : legal) {
            if (c instanceof Command.ChooseLeadershipCard l) {
                option(b.catalog().leadershipCards().get(l.card()).printedName() + resolutions(l.resolution().stream().toList()), l);
            } else if (c instanceof Command.UseSubtlePlanning x) {
                option("Wait. " + eventCard(x.card()), x);
            }
        }
    }

    private String leadershipCard(LeadershipCardId id) {
        LeadershipCardDef d = b.catalog().leadershipCards().get(id);
        Map<String, Long> units = d.startingUnits().stream().collect(Collectors.groupingBy(u -> u.key(), LinkedHashMap::new, Collectors.counting()));
        List<String> start = new ArrayList<>(units.entrySet().stream().map(e -> e.getValue() + " " + e.getKey()).toList());
        if (d.startingWorkers() > 0) {
            start.add(d.startingWorkers() + " workers");
        }
        if (d.startingTransports() > 0) {
            start.add(d.startingTransports() + " transports");
        }
        return d.printedName() + (start.isEmpty() ? "" : " (you start with " + String.join(", ", start) + ")") + ": " + line(d.cardText());
    }

    private String heroCard(UnitId hero) {
        return b.state().units().get(hero).heroFrom().map(this::leadershipCard).orElse(hero.type().key());
    }

    private String card(CardId id) {
        CardDef d = b.catalog().cards().get(id);
        return d instanceof CardDef.TechnologyCard t ? t.techName() + ": " + line(t.cardText()) : d.printedName();
    }

    private String eventCard(EventCardId id) {
        return eventCardName(id) + ": " + line(b.catalog().eventCards().get(id).cardText());
    }

    private String eventCardName(EventCardId id) {
        return b.catalog().eventCards().get(id).printedName();
    }

    /** A card's choices as the engine names them, with names for ids and without what is paid with: that is the fast layer's business. */
    private String resolutions(java.util.Collection<?> chosen) {
        if (chosen.isEmpty()) {
            return "";
        }
        String s = chosen.stream().map(Object::toString).collect(Collectors.joining("; "));
        for (Map.Entry<EventCardId, EventCardDef> e : b.catalog().eventCards().entrySet()) {
            s = s.replace(e.getKey().toString(), e.getValue().printedName());
        }
        for (Map.Entry<LeadershipCardId, LeadershipCardDef> e : b.catalog().leadershipCards().entrySet()) {
            s = s.replace(e.getKey().toString(), e.getValue().printedName());
        }
        for (Transport t : b.state().transports().values()) {
            s = s.replace(t.id().toString(), t.id().owner().leader() + "'s on " + route(t.route()));
        }
        s = java.util.regex.Pattern.compile("RouteId\\[\\w+=(\\d+)\\]").matcher(s).replaceAll(m -> route(new RouteId(Integer.parseInt(m.group(1)))));
        s = s.replace(", destroyed=[]", "").replaceAll(",? ?payment=Payment\\[workers=\\{[^}]*\\}, tokens=\\{[^}]*\\}\\]", "").replace("Optional.empty", "none");
        for (String before = ""; !before.equals(s); ) {
            before = s;
            s = s.replaceAll("\\b\\w+Id\\[\\w+=([^\\[\\],]+)\\]", "$1");
        }
        return " -> " + s;
    }

    private static String line(String text) {
        return text.replaceAll("\\s+", " ").trim();
    }

    // ---- setup ---------------------------------------------------------------------------------

    private void planet(List<Command> legal) {
        text.append("Setup: you place one of your planets. Its neighbours are what you can expand to, and who can reach you.\n");
        for (Command c : legal) {
            if (c instanceof Command.PlacePlanet p) {
                option(planet(p.planet()) + p.attachment().map(a -> "; next to " + a.existingPlanet().name() + " (its side "
                        + a.existingPlanetPrintedSide() + ", side " + a.newPlanetPrintedSide() + " of the new one)").orElse(""), p);
            }
        }
    }

    private String planet(PlanetId p) {
        List<String> areas = new ArrayList<>();
        for (int a = 0; a < b.areaCount(p); a++) {
            areas.add(area(p, a));
        }
        return p.name() + " {" + String.join("; ", areas) + "}";
    }

    private String area(PlanetId p, int a) {
        AreaDef d = b.area(p, a);
        return a + ":" + b.resourceOf(p, a).map(r -> " " + r.type().name().toLowerCase() + r.capacity()).orElse("")
                + (d.conquestPoints() > 0 ? " cp" + d.conquestPoints() : "") + (d.strategic() ? " strategic" : "")
                + (d.restriction() == AreaRestriction.ANY ? "" : " " + d.restriction().name().toLowerCase().replace('_', '-'));
    }

    private void base(List<Command> legal) {
        text.append("Setup: do you found your first base on the planet you just placed? You found exactly one, on one of your two planets, ")
                .append("and your starting units go there. A base takes in the resources of its planet's areas you hold; its own area counts as held.\n");
        for (Command c : legal) {
            if (c instanceof Command.PlaceBase p) {
                option(p.planet().name() + ", area " + area(p.planet(), p.areaIndex()), p);
            } else if (c instanceof Command.DeclineBasePlacement) {
                option("Not here: on the other planet, later", c);
            }
        }
    }

    private void startingForces(List<Command> legal) {
        // GAL-BW-145: Brood War lists them on the Stage I Leadership card, a scenario for each planet of his.
        List<UnitDefId> units = ScenarioQuery.currentStartingForce(b.state()).isPresent()
                ? ScenarioQuery.currentStartingForce(b.state()).get().force().units() : b.broodWar() ? b.mine().chosenLeadershipCards().stream().map(b.catalog().leadershipCards()::get)
                .flatMap(d -> d.startingUnits().stream()).toList() : b.catalog().factionSheets().get(b.mine().faction()).startingUnits();
        text.append("Setup: where do your starting units and your transport go? Units collect the resource of the area they stand in, ")
                .append("and the first Mobilize takes them from there.\n");
        for (Command c : legal) {
            if (c instanceof Command.PlaceStartingForces p) {
                List<String> where = new ArrayList<>();
                for (int i = 0; i < p.unitAreaIndexes().size(); i++) {
                    String unit = i < units.size() ? units.get(i).key() : "unit";
                    where.add(unit + " in area " + p.unitAreaIndexes().get(i));
                }
                option(where.stream().sorted().collect(Collectors.joining(", ")) + p.transportRoute().map(r -> "; transport " + route(r)).orElse(""), p);
            }
        }
    }

    private String route(RouteId route) {
        return b.routePlanets(route).stream().map(PlanetId::name).sorted().collect(Collectors.joining("-"));
    }
}
