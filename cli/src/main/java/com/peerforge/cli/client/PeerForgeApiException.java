package com.peerforge.cli.client;

public class PeerForgeApiException extends RuntimeException {

    private final int statusCode;

    public PeerForgeApiException(int statusCode, String message) {
        super(message);
        this.statusCode = statusCode;
    }

    public PeerForgeApiException(String message, Throwable cause) {
        super(message, cause);
        this.statusCode = 0;
    }

    public int getStatusCode() {
        return statusCode;
    }
}
