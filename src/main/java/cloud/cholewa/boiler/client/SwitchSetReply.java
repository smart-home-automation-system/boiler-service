package cloud.cholewa.boiler.client;

import com.fasterxml.jackson.annotation.JsonProperty;

/**
 * What a Shelly Gen2+ answers to {@code Switch.Set} (HAS-560): the state of the relay before the command.
 * {@code shelly-client} has no model of it - its own {@code switchSet} reads no body.
 *
 * @param wasOn whether the relay was on before the command; {@code null} when the answer is not one of a Shelly
 */
public record SwitchSetReply(@JsonProperty("was_on") Boolean wasOn) {
}
