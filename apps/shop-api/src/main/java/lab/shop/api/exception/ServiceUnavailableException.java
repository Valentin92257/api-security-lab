package lab.shop.api.exception;

/**
 * Внутренний ресурс защиты исчерпан; admission закрывается.
 */
public class ServiceUnavailableException extends RuntimeException {

    public ServiceUnavailableException(String message) {
        super(message);
    }
}
