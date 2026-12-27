package ai.strategist;

import ai.api.TableTalk;
import ai.api.Usage;

/** An adapter's answer to the chat, with what it cost: metered as a {@link PlanResponse} is. */
public record TalkResponse(TableTalk.Answer answer, Usage usage) {

    public static TalkResponse none(String why) {
        return new TalkResponse(TableTalk.Answer.none(why), Usage.NONE);
    }
}
