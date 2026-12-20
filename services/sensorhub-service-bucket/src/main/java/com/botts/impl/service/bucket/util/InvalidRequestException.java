package com.botts.impl.service.bucket.util;

import java.io.IOException;

public class InvalidRequestException extends IOException
{

    public enum ErrorCode
    {
        UNSUPPORTED_OPERATION,
        BAD_REQUEST,
        NOT_FOUND,
        BAD_PAYLOAD,
        REQUEST_REJECTED,
        REQUEST_ACCEPTED_TIMEOUT,
        PAYLOAD_TOO_LARGE,
        FORBIDDEN,
        TOO_MANY_REQUESTS,
        INSUFFICIENT_STORAGE,
        INTERNAL_ERROR
    }


    ErrorCode errorCode;
    private final int retryAfterSeconds;


    public InvalidRequestException(ErrorCode errorCode, String msg)
    {
        this(errorCode, msg, null, 0);
    }


    public InvalidRequestException(ErrorCode errorCode, String msg, Throwable e)
    {
        this(errorCode, msg, e, 0);
    }


    public InvalidRequestException(ErrorCode errorCode, String msg, Throwable e, int retryAfterSeconds)
    {
        super(msg, e);
        this.errorCode = errorCode;
        this.retryAfterSeconds = Math.max(0, retryAfterSeconds);
    }


    public ErrorCode getErrorCode()
    {
        return errorCode;
    }


    public int getRetryAfterSeconds()
    {
        return retryAfterSeconds;
    }
}
