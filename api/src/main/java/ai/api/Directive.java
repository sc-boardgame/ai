package ai.api;

/**
 * What a contingency does when its trigger fires (docs/architecture.md §5.10): switch to a play
 * ({@code play}/{@code target}), or a concrete order ({@code orderType}/{@code planet}), or both;
 * {@code note} is the intent in words. Empty strings mean "not given".
 */
public record Directive(String play, String target, String orderType, String planet, String note) {

    public Directive {
        play = play == null ? "" : play;
        target = target == null ? "" : target;
        orderType = orderType == null ? "" : orderType;
        planet = planet == null ? "" : planet;
        note = note == null ? "" : note;
    }

    public static Directive order(String orderType, String planet, String note) {
        return new Directive("", "", orderType, planet, note);
    }

    public static Directive play(String play, String target, String note) {
        return new Directive(play, target, "", "", note);
    }

    public boolean hasOrder() {
        return !orderType.isEmpty() && !planet.isEmpty();
    }

    public boolean hasPlay() {
        return !play.isEmpty();
    }
}
