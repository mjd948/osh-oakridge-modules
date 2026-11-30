package com.botts.api.service.bucket;

import javax.servlet.http.HttpServletRequest;

public interface IObjectHandler extends IResourceHandler {

    String getObjectPattern();

    default boolean canHandleRequest(HttpServletRequest request) {
        return false;
    }

    /**
     * Whether this handler takes the request, given the bucket name and object key the bucket
     * service parsed from it on the container thread. Prefer this to reading
     * {@code request.getPathInfo()}: requests are handled asynchronously, and by then Jetty may
     * already have cleared the servlet path info. Defaults to {@link #canHandleRequest(HttpServletRequest)}.
     */
    default boolean canHandleRequest(String bucketName, String objectKey, HttpServletRequest request) {
        return canHandleRequest(request);
    }

}
