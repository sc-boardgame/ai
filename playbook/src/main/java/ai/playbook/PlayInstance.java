package ai.playbook;

import engine.state.OrderType;
import engine.state.PlanetId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * A play grounded on the board: its target (and source) planet and a worth estimate. The instance
 * id ({@code NAME(target)}) is what the journal and {@code SeatMemory} carry so a placed order can
 * be traced back to the play it serves.
 */
public record PlayInstance(Play play, PlanetId target, Optional<PlanetId> source, double worth) {

    public String id() {
        return play.name() + "(" + target.name() + ")";
    }

    /** One concrete order of the pattern. */
    public record Step(int index, OrderType type, PlanetId planet, Play.Timing timing, int mustStayBelow) {
    }

    public List<Step> steps() {
        List<Step> out = new ArrayList<>();
        for (int i = 0; i < play.orders().size(); i++) {
            Play.OrderSpec spec = play.orders().get(i);
            PlanetId planet = spec.where() == Play.Where.TARGET ? target : source.orElse(target);
            out.add(new Step(i, spec.type(), planet, spec.timing(), spec.mustStayBelow()));
        }
        return out;
    }
}
