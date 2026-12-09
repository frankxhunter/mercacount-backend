package com.mercacount.exceptions;

public class CatalogUnavailableException extends RuntimeException {
    public CatalogUnavailableException(String msg) {
        super(msg);
    }

    public CatalogUnavailableException(String msg, Throwable cause) {
        super(msg, cause);
    }
}
