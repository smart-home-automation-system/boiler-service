package cloud.cholewa.boiler.infrastructure.error;

//A read of the history of the furnace (HAS-574) over a period the API refuses: from after to, or more days than the read
//may take. Answered 400 INVALID_PERIOD by a DomainExceptionProcessor of cholewa-commons (ExceptionHandlerConfig); the
//message - built from the dates alone - is answered as details
public final class InvalidPeriodException extends RuntimeException {

    public InvalidPeriodException(final String reason) {
        super(reason);
    }
}
