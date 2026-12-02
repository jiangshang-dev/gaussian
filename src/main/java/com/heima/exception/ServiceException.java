package com.heima.exception;

/**
 * 业务异常。参数用 String.format 拼进消息。
 */
public class ServiceException extends RuntimeException {

    public ServiceException(String message) {
        super(message);
    }

    public ServiceException(String message, Object... params) {
        super(params == null || params.length == 0 ? message : String.format(message, params));
    }
}
