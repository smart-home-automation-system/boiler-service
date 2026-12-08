package cloud.cholewa.boiler.client;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import cloud.cholewa.boiler.config.ShellyConfig;
import cloud.cholewa.boiler.infrastructure.error.BoilerException;
import cloud.cholewa.shelly.model.Relay;
import cloud.cholewa.shelly.model.ShellyPro4StatusResponse;
import lombok.SneakyThrows;
import mockwebserver3.MockResponse;
import mockwebserver3.MockWebServer;
import mockwebserver3.SocketEffect;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.netty.http.client.HttpClient;
import reactor.test.StepVerifier;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

class ShellyClientTest {


    private final ShellyCallListener callListener = mock(ShellyCallListener.class);
    private final ShellyCallListener guardListener = mock(ShellyCallListener.class);
    private final ShellyCallListener cutListener = mock(ShellyCallListener.class);
    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

    private MockWebServer mockWebServer;
    private ShellyClient sut;

    @BeforeEach
    @SneakyThrows
    void setUp() {
        mockWebServer = new MockWebServer();
        mockWebServer.start();
        logs.start();
        ((Logger) LoggerFactory.getLogger(ShellyClient.class)).addAppender(logs);

        ShellyConfig config = new ShellyConfig();

        ReflectionTestUtils.setField(config, "boilerHost", mockWebServer.getHostName());
        ReflectionTestUtils.setField(config, "boilerPort", mockWebServer.getPort());
        ReflectionTestUtils.setField(config, "relayFurnace", "0");
        ReflectionTestUtils.setField(config, "relayWaterPump", "1");
        ReflectionTestUtils.setField(config, "relayHeating", "2");
        ReflectionTestUtils.setField(config, "guardHost", mockWebServer.getHostName());
        ReflectionTestUtils.setField(config, "guardPort", mockWebServer.getPort());

        sut = new ShellyClient(config, WebClient.create(), callListener, guardListener, cutListener);
    }

    @AfterEach
    void tearDown() {
        mockWebServer.close();
        ((Logger) LoggerFactory.getLogger(ShellyClient.class)).detachAppender(logs);
    }

    //HAS-558: the answer of the Plus 1PM as the guard of the boiler room sends it, its timer fields included
    @Test
    @SneakyThrows
    void should_read_the_power_guard() {
        mockWebServer.enqueue(new MockResponse.Builder()
            .code(HttpStatus.OK.value())
            .addHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
            .body("""
                {"id":0,"source":"timer","output":true,"timer_started_at":1764583176.12,"timer_duration":15.00,
                 "apower":1.2,"voltage":231.4,"freq":50.0,"current":0.012,
                 "aenergy":{"total":12.345,"by_minute":[0.0,0.0,0.0],"minute_ts":1764583200},
                 "ret_aenergy":{"total":0.000,"by_minute":[0.0,0.0,0.0],"minute_ts":1764583200},
                 "temperature":{"tC":38.1,"tF":100.6}}
                """)
            .build()
        );

        sut.getPowerGuardStatus()
            .as(StepVerifier::create)
            .assertNext(status -> assertThat(status.getOutput()).isTrue())
            .verifyComplete();

        assertThat(mockWebServer.takeRequest().getTarget()).isEqualTo("/rpc/Switch.GetStatus?id=0");
        verify(guardListener).recordAnswer(ShellyCall.STATUS);
        verifyNoMoreInteractions(guardListener);
        verifyNoInteractions(callListener);
    }

    //the guard has a monitor of its own: its failures must never count against the Pro 4, and the other way
    //round. A failed read is logged at ERROR, like every failed call of the Pro 4
    @Test
    void should_tell_the_listener_of_the_guard_alone_that_the_guard_failed() {
        mockWebServer.enqueue(new MockResponse.Builder()
            .code(HttpStatus.INTERNAL_SERVER_ERROR.value())
            .build()
        );

        sut.getPowerGuardStatus()
            .as(StepVerifier::create)
            .verifyErrorSatisfies(throwable -> assertThat(throwable)
                .isInstanceOf(BoilerException.class)
                .hasMessage("Error fetching power guard status"));

        verify(guardListener).recordFailure(ShellyCall.STATUS, CallFailure.ANSWERED);
        verifyNoMoreInteractions(guardListener);
        verifyNoInteractions(callListener);
        assertThat(logs.list)
            .extracting(ILoggingEvent::getLevel, ILoggingEvent::getFormattedMessage)
            .containsExactly(tuple(Level.ERROR, "Error fetching power guard status"));
    }

    //"{}" - another device on the address, a portal - decodes into a switch of nulls, not one that is off
    @Test
    void should_tell_the_listener_of_the_guard_that_its_answer_was_not_one() {
        mockWebServer.enqueue(new MockResponse.Builder()
            .code(HttpStatus.OK.value())
            .addHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
            .body("{}")
            .build()
        );

        sut.getPowerGuardStatus().as(StepVerifier::create).verifyError(BoilerException.class);

        verify(guardListener).recordFailure(ShellyCall.STATUS, CallFailure.ANSWERED);
        verifyNoMoreInteractions(guardListener);
    }

    @Test
    void should_tell_the_listener_of_the_guard_that_the_guard_is_unreachable() {
        mockWebServer.close();

        sut.getPowerGuardStatus().as(StepVerifier::create).verifyError(BoilerException.class);

        verify(guardListener).recordFailure(ShellyCall.STATUS, CallFailure.SILENT);
        verifyNoInteractions(callListener);
    }

    //HAS-560: one command the guard reverses itself - the answer of a Plus 1PM to Switch.Set
    @Test
    @SneakyThrows
    void should_cut_the_power_of_the_pro_4_for_15_seconds() {
        mockWebServer.enqueue(new MockResponse.Builder()
            .code(HttpStatus.OK.value())
            .addHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
            .body("{\"was_on\":true}")
            .build()
        );

        sut.cutPowerGuard()
            .as(StepVerifier::create)
            .assertNext(reply -> assertThat(reply.wasOn()).isTrue())
            .verifyComplete();

        assertThat(mockWebServer.takeRequest().getTarget()).isEqualTo("/rpc/Switch.Set?id=0&on=false&toggle_after=15");
        assertThat(mockWebServer.getRequestCount()).isOne();
        verify(guardListener).recordAnswer(ShellyCall.COMMAND);
        verifyNoMoreInteractions(guardListener);
        verifyNoInteractions(callListener, cutListener);
    }

    //never retried: a cut that failed may have been carried out
    @Test
    void should_not_retry_a_cut_that_failed() {
        mockWebServer.enqueue(new MockResponse.Builder().code(HttpStatus.INTERNAL_SERVER_ERROR.value()).build());
        mockWebServer.enqueue(new MockResponse.Builder()
            .code(HttpStatus.OK.value())
            .addHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
            .body("{\"was_on\":true}")
            .build()
        );

        sut.cutPowerGuard()
            .as(StepVerifier::create)
            .verifyErrorSatisfies(throwable -> assertThat(throwable)
                .isInstanceOf(BoilerException.class)
                .hasMessage("Error cutting the power of the boiler room Shelly"));

        assertThat(mockWebServer.getRequestCount()).isOne();
        verify(guardListener).recordFailure(ShellyCall.COMMAND, CallFailure.ANSWERED);
        verifyNoInteractions(callListener, cutListener);
    }

    //"{}" is not the answer of a Shelly to a command: never read as a cut carried out
    @Test
    void should_not_take_an_answer_that_is_not_one_for_a_cut() {
        mockWebServer.enqueue(new MockResponse.Builder()
            .code(HttpStatus.OK.value())
            .addHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
            .body("{}")
            .build()
        );

        sut.cutPowerGuard()
            .as(StepVerifier::create)
            .verifyError(BoilerException.class);

        verify(guardListener).recordFailure(ShellyCall.COMMAND, CallFailure.ANSWERED);
    }

    //HAS-560: the guard found off with no cut behind it - switched on, no timer
    @Test
    @SneakyThrows
    void should_switch_the_power_guard_on() {
        mockWebServer.enqueue(new MockResponse.Builder()
            .code(HttpStatus.OK.value())
            .addHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
            .body("{\"was_on\":false}")
            .build()
        );

        sut.switchPowerGuardOn()
            .as(StepVerifier::create)
            .assertNext(reply -> assertThat(reply.wasOn()).isFalse())
            .verifyComplete();

        assertThat(mockWebServer.takeRequest().getTarget()).isEqualTo("/rpc/Switch.Set?id=0&on=true");
        verify(guardListener).recordAnswer(ShellyCall.COMMAND);
        verifyNoInteractions(callListener, cutListener);
    }

    @Test
    void should_not_retry_switching_the_power_guard_on() {
        mockWebServer.enqueue(new MockResponse.Builder().code(HttpStatus.INTERNAL_SERVER_ERROR.value()).build());

        sut.switchPowerGuardOn()
            .as(StepVerifier::create)
            .verifyErrorSatisfies(throwable -> assertThat(throwable)
                .isInstanceOf(BoilerException.class)
                .hasMessage("Error switching the power guard on"));

        assertThat(mockWebServer.getRequestCount()).isOne();
        verify(guardListener).recordFailure(ShellyCall.COMMAND, CallFailure.ANSWERED);
    }

    //and a call of the Pro 4 is never heard by the monitor of the guard
    @Test
    void should_not_tell_the_listener_of_the_guard_about_a_call_of_the_pro_4() {
        mockWebServer.enqueue(new MockResponse.Builder()
            .code(HttpStatus.INTERNAL_SERVER_ERROR.value())
            .build()
        );

        sut.getFurnaceStatus().as(StepVerifier::create).verifyError(BoilerException.class);

        verify(callListener).recordFailure(ShellyCall.STATUS, CallFailure.ANSWERED);
        verifyNoInteractions(guardListener);
    }

    //the listener decides when the household is told the device is gone, from these two signals
    @Test
    void should_tell_the_listener_that_the_device_answered() {
        mockWebServer.enqueue(new MockResponse.Builder()
            .code(HttpStatus.OK.value())
            .addHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
            .body("{\"ison\": true}")
            .build()
        );

        sut.controlFurnace(true).as(StepVerifier::create).expectNextCount(1).verifyComplete();

        verify(callListener).recordAnswer(ShellyCall.COMMAND);
        verifyNoMoreInteractions(callListener);
    }

    @Test
    void should_tell_the_listener_that_the_device_answered_with_an_error() {
        mockWebServer.enqueue(new MockResponse.Builder()
            .code(HttpStatus.INTERNAL_SERVER_ERROR.value())
            .build()
        );

        sut.getFurnaceStatus().as(StepVerifier::create).verifyError(BoilerException.class);

        verify(callListener).recordFailure(ShellyCall.STATUS, CallFailure.ANSWERED);
        verifyNoMoreInteractions(callListener);
    }

    //a 200 that is not the answer of a Shelly - a captive portal, another device on the address
    @Test
    void should_tell_the_listener_that_the_answer_was_not_one() {
        mockWebServer.enqueue(new MockResponse.Builder()
            .code(HttpStatus.OK.value())
            .addHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
            .body("{ not json")
            .build()
        );

        sut.getHeatingPumpStatus().as(StepVerifier::create).verifyError(BoilerException.class);

        verify(callListener).recordFailure(ShellyCall.STATUS, CallFailure.ANSWERED);
        verifyNoMoreInteractions(callListener);
    }

    //valid JSON of another shape decodes into an object of nulls, which read as "the relay is off"
    @Test
    void should_tell_the_listener_that_the_answer_was_not_the_one_of_a_shelly() {
        mockWebServer.enqueue(new MockResponse.Builder()
            .code(HttpStatus.OK.value())
            .addHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
            .body("{\"code\": -103, \"message\": \"No handler\"}")
            .build()
        );
        mockWebServer.enqueue(new MockResponse.Builder()
            .code(HttpStatus.OK.value())
            .addHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
            .body("{}")
            .build()
        );

        sut.getFurnaceStatus().as(StepVerifier::create).verifyError(BoilerException.class);
        sut.controlFurnace(false).as(StepVerifier::create).verifyError(BoilerException.class);

        verify(callListener).recordFailure(ShellyCall.STATUS, CallFailure.ANSWERED);
        verify(callListener).recordFailure(ShellyCall.COMMAND, CallFailure.ANSWERED);
        verifyNoMoreInteractions(callListener);
    }

    //completes without a value, so without this it would count as neither
    @Test
    void should_tell_the_listener_that_the_answer_was_empty() {
        mockWebServer.enqueue(new MockResponse.Builder()
            .code(HttpStatus.OK.value())
            .build()
        );

        sut.getWaterPumpStatus()
            .as(StepVerifier::create)
            .verifyErrorSatisfies(throwable -> assertThat(throwable)
                .isInstanceOf(BoilerException.class)
                .hasMessage("Error fetching water pump status"));

        verify(callListener).recordFailure(ShellyCall.STATUS, CallFailure.ANSWERED);
        verifyNoMoreInteractions(callListener);
    }

    //a live device refusing the call - authentication switched on, a path changed by a firmware
    //update - is not driven either
    @Test
    void should_tell_the_listener_that_the_device_refused_the_call() {
        mockWebServer.enqueue(new MockResponse.Builder()
            .code(HttpStatus.UNAUTHORIZED.value())
            .build()
        );

        sut.controlHeatingPump(true).as(StepVerifier::create).verifyError(BoilerException.class);

        verify(callListener).recordFailure(ShellyCall.COMMAND, CallFailure.ANSWERED);
        verifyNoMoreInteractions(callListener);
    }

    @Test
    void should_tell_the_listener_that_the_device_is_unreachable() {
        mockWebServer.close();

        sut.controlWaterPump(true).as(StepVerifier::create).verifyError(BoilerException.class);

        verify(callListener).recordFailure(ShellyCall.COMMAND, CallFailure.SILENT);
        verifyNoMoreInteractions(callListener);
    }

    //HAS-559: the rule that decides a cut of the power hears every call of the Pro 4, the way it ended included
    @Test
    void should_tell_the_rule_of_the_power_cut_about_every_call_of_the_pro_4() {
        mockWebServer.enqueue(new MockResponse.Builder()
            .code(HttpStatus.OK.value())
            .addHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
            .body("{\"ison\": true}")
            .build()
        );
        mockWebServer.enqueue(new MockResponse.Builder()
            .code(HttpStatus.INTERNAL_SERVER_ERROR.value())
            .build()
        );

        sut.controlFurnace(true).as(StepVerifier::create).expectNextCount(1).verifyComplete();
        sut.getFurnaceStatus().as(StepVerifier::create).verifyError(BoilerException.class);

        verify(cutListener).recordAnswer(ShellyCall.COMMAND);
        verify(cutListener).recordFailure(ShellyCall.STATUS, CallFailure.ANSWERED);
        verifyNoMoreInteractions(cutListener);
    }

    //the guard is no evidence of a hung Pro 4: the rule hears of it from the service that reads it
    @Test
    void should_not_tell_the_rule_of_the_power_cut_about_a_call_of_the_guard() {
        mockWebServer.close();

        sut.getPowerGuardStatus().as(StepVerifier::create).verifyError(BoilerException.class);

        verifyNoInteractions(cutListener);
    }

    //a connection the device drops before it answers is the silence of a hung Pro 4
    @Test
    void should_tell_the_listeners_that_the_device_dropped_the_connection_without_an_answer() {
        mockWebServer.enqueue(new MockResponse.Builder().onRequestStart(new SocketEffect.CloseSocket()).build());

        sut.getFurnaceStatus().as(StepVerifier::create).verifyError(BoilerException.class);

        verify(callListener).recordFailure(ShellyCall.STATUS, CallFailure.SILENT);
        verify(cutListener).recordFailure(ShellyCall.STATUS, CallFailure.SILENT);
    }

    //no answer in time - the response timeout of AppConfig, shortened here - is silence as well
    @Test
    void should_tell_the_listeners_that_the_device_did_not_answer_in_time() {
        final ShellyConfig config = new ShellyConfig();
        ReflectionTestUtils.setField(config, "boilerHost", mockWebServer.getHostName());
        ReflectionTestUtils.setField(config, "boilerPort", mockWebServer.getPort());
        ReflectionTestUtils.setField(config, "relayFurnace", "0");
        final WebClient slowAnswers = WebClient.builder()
            .clientConnector(new ReactorClientHttpConnector(
                HttpClient.create().responseTimeout(Duration.ofMillis(300))))
            .build();
        final ShellyClient client = new ShellyClient(config, slowAnswers, callListener, guardListener, cutListener);
        mockWebServer.enqueue(new MockResponse.Builder().onResponseStart(SocketEffect.Stall.INSTANCE).build());

        client.getFurnaceStatus().as(StepVerifier::create).verifyError(BoilerException.class);

        verify(callListener).recordFailure(ShellyCall.STATUS, CallFailure.SILENT);
        verify(cutListener).recordFailure(ShellyCall.STATUS, CallFailure.SILENT);
    }

    @Test
    void should_get_water_pump_status() {
        mockWebServer.enqueue(new MockResponse.Builder()
            .code(HttpStatus.OK.value())
            .addHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
            .body("""
                {
                    "output": true
                }
                """)
            .build()
        );

        sut.getWaterPumpStatus()
            .as(StepVerifier::create)
            .assertNext(
                response -> {
                    assertThat(response).isInstanceOf(ShellyPro4StatusResponse.class);
                    assertThat(response.getOutput()).isTrue();
                }
            )
            .verifyComplete();
    }

    @Test
    void should_throw_exception_when_error_during_getting_water_pump_status() {
        mockWebServer.enqueue(new MockResponse.Builder()
            .code(HttpStatus.INTERNAL_SERVER_ERROR.value())
            .build()
        );

        sut.getWaterPumpStatus()
            .as(StepVerifier::create)
            .verifyErrorSatisfies(throwable -> assertThat(throwable).isInstanceOf(BoilerException.class));
    }

    @Test
    void should_control_water_pump() {
        mockWebServer.enqueue(new MockResponse.Builder()
            .code(HttpStatus.OK.value())
            .addHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
            .body("""
                {
                    "ison": false
                }
                """)
            .build()
        );

        sut.controlWaterPump(false)
            .as(StepVerifier::create)
            .assertNext(
                response -> {
                    assertThat(response).isInstanceOf(Relay.class);
                    assertThat(response.getIson()).isFalse();
                }
            )
            .verifyComplete();
    }

    @Test
    void should_throw_exception_when_error_during_controlling_water_pump() {
        mockWebServer.enqueue(new MockResponse.Builder()
            .code(HttpStatus.BAD_GATEWAY.value())
            .build()
        );

        sut.controlWaterPump(false)
            .as(StepVerifier::create)
            .verifyErrorSatisfies(throwable -> assertThat(throwable).isInstanceOf(BoilerException.class));
    }

    @Test
    void should_get_heating_pump_status() {
        mockWebServer.enqueue(new MockResponse.Builder()
            .code(HttpStatus.OK.value())
            .addHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
            .body("""
                {
                    "output": false
                }
                """)
            .build()
        );

        sut.getHeatingPumpStatus()
            .as(StepVerifier::create)
            .assertNext(
                response -> {
                    assertThat(response).isInstanceOf(ShellyPro4StatusResponse.class);
                    assertThat(response.getOutput()).isFalse();
                }
            )
            .verifyComplete();
    }

    @Test
    void should_throw_exception_when_error_during_getting_heating_pump_status() {
        mockWebServer.enqueue(new MockResponse.Builder()
            .code(HttpStatus.REQUEST_TIMEOUT.value())
            .build()
        );

        sut.getHeatingPumpStatus()
            .as(StepVerifier::create)
            .verifyErrorSatisfies(throwable -> assertThat(throwable).isInstanceOf(BoilerException.class));
    }

    @Test
    void should_control_heating_pump() {
        mockWebServer.enqueue(new MockResponse.Builder()
            .code(HttpStatus.OK.value())
            .addHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
            .body("""
                {
                    "ison": false
                }
                """)
            .build()
        );

        sut.controlHeatingPump(false)
            .as(StepVerifier::create)
            .assertNext(
                response -> {
                    assertThat(response).isInstanceOf(Relay.class);
                    assertThat(response.getIson()).isFalse();
                }
            )
            .verifyComplete();
    }

    @Test
    void should_throw_exception_when_error_during_controlling_heating_pump() {
        mockWebServer.enqueue(new MockResponse.Builder()
            .code(HttpStatus.TOO_MANY_REQUESTS.value())
            .build()
        );

        sut.controlHeatingPump(false)
            .as(StepVerifier::create)
            .verifyErrorSatisfies(throwable -> assertThat(throwable).isInstanceOf(BoilerException.class));
    }

    //HAS-571: the answer of output 0 of the Pro 4PM with the burner on - its power read with the decimals it has
    @Test
    @SneakyThrows
    void should_get_furnace_status() {
        mockWebServer.enqueue(new MockResponse.Builder()
            .code(HttpStatus.OK.value())
            .addHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
            .body("""
                {"id":0,"source":"HTTP_in","output":true,"apower":12.3,"voltage":230.9,"freq":50.0,
                 "current":0.057,"pf":0.94,
                 "aenergy":{"total":4521.837,"by_minute":[205.112,206.004,204.981],"minute_ts":1764583200},
                 "ret_aenergy":{"total":0.000,"by_minute":[0.0,0.0,0.0],"minute_ts":1764583200},
                 "temperature":{"tC":41.2,"tF":106.2}}
                """)
            .build()
        );

        sut.getFurnaceStatus()
            .as(StepVerifier::create)
            .assertNext(
                response -> {
                    assertThat(response.getOutput()).isTrue();
                    assertThat(response.getApower()).isEqualTo(12.3);
                }
            )
            .verifyComplete();

        assertThat(mockWebServer.takeRequest().getTarget()).isEqualTo("/rpc/Switch.GetStatus?id=0");
    }

    //enabled and idle the output draws about 1.5 W: not truncated to 1, as an integer would read it
    @Test
    void should_read_the_power_of_an_idle_furnace_with_its_decimals() {
        mockWebServer.enqueue(new MockResponse.Builder()
            .code(HttpStatus.OK.value())
            .addHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
            .body("""
                {"id":0,"output":true,"apower":1.5,"pf":0.57}
                """)
            .build()
        );

        sut.getFurnaceStatus()
            .as(StepVerifier::create)
            .assertNext(response -> assertThat(response.getApower()).isEqualTo(1.5))
            .verifyComplete();
    }

    @Test
    void should_throw_exception_when_error_during_getting_furnace_status() {
        mockWebServer.enqueue(new MockResponse.Builder()
            .code(HttpStatus.BAD_GATEWAY.value())
            .build()
        );

        sut.getFurnaceStatus()
            .as(StepVerifier::create)
            .verifyErrorSatisfies(throwable -> assertThat(throwable).isInstanceOf(BoilerException.class));
    }

    @Test
    void should_control_furnace() {
        mockWebServer.enqueue(new MockResponse.Builder()
            .code(HttpStatus.OK.value())
            .addHeader(HttpHeaders.CONTENT_TYPE, MediaType.APPLICATION_JSON_VALUE)
            .body("""
                {
                    "ison": false
                }
                """)
            .build()
        );

        sut.controlFurnace(false)
            .as(StepVerifier::create)
            .assertNext(
                response -> {
                    assertThat(response).isInstanceOf(Relay.class);
                    assertThat(response.getIson()).isFalse();
                }
            )
            .verifyComplete();
    }

    @Test
    void should_throw_exception_when_error_during_controlling_furnace() {
        mockWebServer.enqueue(new MockResponse.Builder()
            .code(HttpStatus.GATEWAY_TIMEOUT.value())
            .build()
        );

        sut.controlFurnace(false)
            .as(StepVerifier::create)
            .verifyErrorSatisfies(throwable -> assertThat(throwable).isInstanceOf(BoilerException.class));
    }
}
