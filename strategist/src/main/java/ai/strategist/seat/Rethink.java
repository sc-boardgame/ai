package ai.strategist.seat;

import ai.brain.board.Board;
import ai.brain.board.BoardText;
import ai.brain.seat.PlacedOrder;
import ai.brain.seat.SeatMemory;
import engine.state.PlanetId;
import engine.view.RedactedOrder;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** What the strategist is told when he thinks about his plan again in the middle of a round. */
final class Rethink {

    private Rethink() {
    }

    /**
     * @param toPlace orders still to be placed, 0 once orders are executed
     * @param problems what would go wrong if the plan were carried on
     * @param changes  {@link #changes} since he last looked
     */
    static String text(Board b, SeatMemory memory, int toPlace, List<String> problems, List<String> changes) {
        StringBuilder out = new StringBuilder();
        if (toPlace > 0) {
            out.append("You place your next order now, ").append(toPlace == 1 ? "your last" : "and " + (toPlace - 1) + " more after it")
                    .append(". Think your plan over: it stands unless something better is possible.\n")
                    .append("List every order still to be executed: those of your tokens on the board and the ").append(toPlace)
                    .append(" to be placed, a Defend included. The last order of your list that is not on the board yet is the token you place now.\n");
        } else {
            out.append("You execute one of your orders now. Think over what is left of your round with the board as it is: what you attack, ")
                    .append("where your units go, what you build, what you research.\n")
                    .append("List exactly the orders of your tokens on the board. The first of your list that lies on top of its stack is executed now, ")
                    .append("so write that one out completely: every move, every purchase, the technology.\n");
        }
        if (!changes.isEmpty()) {
            out.append("\nWhat changed on the board since you last thought about it:\n- ").append(String.join("\n- ", changes)).append('\n');
        }
        out.append("\nOrder stacks, bottom to top (the top one is executed first):\n");
        for (PlanetId planet : b.placedPlanets()) {
            List<RedactedOrder> stack = b.view().orderStacks().containsKey(planet) ? List.copyOf(b.view().orderStacks().get(planet)) : List.of();
            if (stack.isEmpty()) {
                continue;
            }
            List<PlacedOrder> ours = memory.ownOrdersOn(planet);
            List<String> names = new ArrayList<>();
            int own = 0;
            for (RedactedOrder o : stack) {
                names.add(!o.owner().equals(b.me()) ? o.owner().leader() : own < ours.size() ? "your " + ours.get(own++).type() : "yours");
            }
            out.append("- ").append(planet.name()).append(": ").append(String.join(", ", names)).append('\n');
        }
        if (!problems.isEmpty()) {
            out.append("\nIf you carry on as planned:\n- ").append(String.join("\n- ", problems)).append('\n');
        }
        return out.toString().stripTrailing();
    }

    /** What is different from {@code seen}, the {@link #areas} of an earlier moment. */
    static List<String> changes(Map<String, String> seen, Map<String, String> now) {
        List<String> out = new ArrayList<>();
        now.forEach((area, is) -> {
            String was = seen.getOrDefault(area, is);
            if (!was.equals(is)) {
                out.add(area + ": was \"" + was + "\", is \"" + is + "\"");
            }
        });
        return out;
    }

    /** Every area as the board text shows it, by planet and number. */
    static Map<String, String> areas(Board b) {
        Map<String, String> out = new LinkedHashMap<>();
        String planet = "";
        for (String line : BoardText.render(b).split("\n")) {
            if (line.startsWith("  area ")) {
                String[] parts = line.substring(7).split(" ", 2);
                out.put(planet + "/" + parts[0], parts.length > 1 ? parts[1] : "");
            } else {
                planet = line.split(" ", 2)[0];
            }
        }
        return out;
    }
}
