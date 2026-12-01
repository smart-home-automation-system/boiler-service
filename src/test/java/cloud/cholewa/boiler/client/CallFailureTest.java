package cloud.cholewa.boiler.client;

import io.netty.handler.timeout.ReadTimeoutException;
import org.junit.jupiter.api.Test;
import org.springframework.core.codec.DecodingException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import org.springframework.web.reactive.function.client.WebClientResponseException;

import java.io.IOException;
import java.net.ConnectException;
import java.net.URI;
import java.util.concurrent.TimeoutException;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * HAS-559: only a Pro 4 that says nothing may ever be a reason to cut its power - every failure of a kind not
 * known here is an answered one.
 */
class CallFailureTest {

    @Test
    void should_read_a_request_that_got_no_response_as_silence() {
        final WebClientRequestException refused = new WebClientRequestException(
            new ConnectException("Connection refused"), HttpMethod.GET, URI.create("http://shelly"), new HttpHeaders());

        assertThat(CallFailure.of(refused)).isEqualTo(CallFailure.SILENT);
    }

    @Test
    void should_read_a_connection_reset_as_silence() {
        assertThat(CallFailure.of(new IOException("Connection reset by peer"))).isEqualTo(CallFailure.SILENT);
    }

    @Test
    void should_read_no_answer_in_time_as_silence() {
        assertThat(CallFailure.of(ReadTimeoutException.INSTANCE)).isEqualTo(CallFailure.SILENT);
        assertThat(CallFailure.of(new TimeoutException("Did not observe any item"))).isEqualTo(CallFailure.SILENT);
    }

    @Test
    void should_find_the_silence_below_a_wrapper() {
        final RuntimeException wrapped = new IllegalStateException("wrapped", new ConnectException("No route to host"));

        assertThat(CallFailure.of(wrapped)).isEqualTo(CallFailure.SILENT);
    }

    @Test
    void should_read_an_error_status_as_an_answer() {
        assertThat(CallFailure.of(WebClientResponseException.create(500, "Internal Server Error", null, null, null)))
            .isEqualTo(CallFailure.ANSWERED);
    }

    //a body that does not decode may carry the IOException of the parser: still an answer
    @Test
    void should_read_a_body_that_does_not_decode_as_an_answer() {
        final DecodingException decoding = new DecodingException("JSON decoding error", new IOException("Unexpected"));

        assertThat(CallFailure.of(decoding)).isEqualTo(CallFailure.ANSWERED);
    }

    @Test
    void should_read_a_failure_of_an_unknown_kind_as_an_answer() {
        assertThat(CallFailure.of(new IllegalStateException("Not the answer of a Shelly")))
            .isEqualTo(CallFailure.ANSWERED);
    }

    @Test
    void should_not_loop_on_a_cause_chain_that_loops() {
        final RuntimeException first = new RuntimeException("first");
        final RuntimeException second = new RuntimeException("second", first);
        first.initCause(second);

        assertThat(CallFailure.of(first)).isEqualTo(CallFailure.ANSWERED);
    }
}
