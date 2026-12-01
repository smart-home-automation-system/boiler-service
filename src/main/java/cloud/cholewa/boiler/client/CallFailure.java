package cloud.cholewa.boiler.client;

import io.netty.handler.timeout.ReadTimeoutException;
import org.springframework.core.codec.CodecException;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.io.IOException;
import java.util.concurrent.TimeoutException;

/**
 * How a failed call to a Shelly ended (HAS-559). A hung Pro 4 says nothing at all - no ping, no RPC - while
 * a device that answers wrongly is alive: only the first may ever be a reason to cut its power.
 */
public enum CallFailure {

    /** Nothing came back: no connection, a refused or reset one, no answer in time. */
    SILENT,
    /**
     * Something came back: an error status, a body that does not decode or is not the model. Also every
     * failure of a kind not known here - a cut of the power is never decided on a guess.
     */
    ANSWERED;

    //a cause chain is short; the bound only keeps a chain that loops from looping here
    private static final int MAX_DEPTH = 16;

    public static CallFailure of(final Throwable failure) {
        Throwable cause = failure;
        for (int depth = 0; cause != null && depth < MAX_DEPTH; depth++) {
            //an answer first: a body that does not decode may carry an IOException of the parser as its cause
            if (cause instanceof WebClientResponseException || cause instanceof CodecException) {
                return ANSWERED;
            }
            if (isSilence(cause)) {
                return SILENT;
            }
            cause = cause.getCause();
        }
        return ANSWERED;
    }

    //WebClientRequestException: the request failed before any response. An IOException covers a connect
    //timeout, a refused, reset or prematurely closed connection; the two timeouts - the response timeout of
    //reactor-netty and one of Reactor - an answer that never came
    private static boolean isSilence(final Throwable cause) {
        return cause instanceof WebClientRequestException
            || cause instanceof IOException
            || cause instanceof ReadTimeoutException
            || cause instanceof TimeoutException;
    }
}
