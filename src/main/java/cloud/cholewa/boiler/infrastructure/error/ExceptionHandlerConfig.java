package cloud.cholewa.boiler.infrastructure.error;

import cloud.cholewa.boiler.infrastructure.error.processor.BoilerExceptionProcessor;
import cloud.cholewa.commons.error.GlobalErrorExceptionHandler;
import cloud.cholewa.commons.error.processor.DomainExceptionProcessor;
import org.springframework.boot.autoconfigure.web.WebProperties;
import org.springframework.boot.webflux.error.ErrorAttributes;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.codec.ServerCodecConfigurer;

import java.util.Map;

import static org.springframework.http.HttpStatus.BAD_REQUEST;

@Configuration
public class ExceptionHandlerConfig {

    @Bean
    @Order(-2)
    public GlobalErrorExceptionHandler globalErrorExceptionHandler(
        final ErrorAttributes errorAttributes,
        final WebProperties webProperties,
        final ApplicationContext applicationContext,
        final ServerCodecConfigurer serverCodecConfigurer
    ) {
        GlobalErrorExceptionHandler globalErrorExceptionHandler = new GlobalErrorExceptionHandler(
            errorAttributes, webProperties.getResources(), applicationContext, serverCodecConfigurer
        );

        globalErrorExceptionHandler.withCustomErrorProcessor(
            Map.ofEntries(
                Map.entry(BoilerException.class, new BoilerExceptionProcessor()),
                //HAS-574: a read of the history of the furnace over a period the API refuses
                Map.entry(InvalidPeriodException.class,
                    new DomainExceptionProcessor(BAD_REQUEST, FurnaceError.INVALID_PERIOD))
            )
        );

        return globalErrorExceptionHandler;
    }
}
