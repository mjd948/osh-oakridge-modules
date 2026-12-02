package org.sensorhub.impl.security.session;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.servlet.http.HttpServletRequest;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.sensorhub.api.security.IPermission;
import org.sensorhub.api.security.IPermissionPath;
import org.sensorhub.api.security.ISecurityManager;
import org.sensorhub.api.security.IUserInfo;
import org.sensorhub.impl.security.BasicSecurityRealmConfig.UserConfig;
import org.slf4j.LoggerFactory;


/**
 * A signed-in account whose roles grant no {@code fileserver[...]} permission (such as a phone's
 * mobile-ingest account) gets a page with a sign-out link instead of the file server's bare 403.
 */
public class NoWebAccessPageTest
{
    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    static final Set<String> WEB_USERS = Set.of("viewer1");


    @Test
    public void phoneAccountIsBlockedFromViewerPages() throws Exception
    {
        var auth = authenticator(true, true);
        assertTrue(auth.isBlockedFromWebApp(request("GET", "/", "text/html,*/*"), "phone1"));
        assertTrue(auth.isBlockedFromWebApp(request("GET", "/?view=lanes", "text/html"), "phone1"));
    }


    @Test
    public void webUsersAreNotBlocked() throws Exception
    {
        var auth = authenticator(true, true);
        assertFalse(auth.isBlockedFromWebApp(request("GET", "/", "text/html"), "viewer1"));
    }


    @Test
    public void phoneApiCallsAreNotTouched() throws Exception
    {
        var auth = authenticator(true, true);
        // the phone's uploads and reads live under /sensorhub and do not ask for HTML
        assertFalse(auth.isBlockedFromWebApp(request("GET", "/sensorhub/buckets/mobile/x", "text/html"), "phone1"));
        assertFalse(auth.isBlockedFromWebApp(request("GET", "/sensorhub", "text/html"), "phone1"));
        assertFalse(auth.isBlockedFromWebApp(request("POST", "/", "text/html"), "phone1"));
        assertFalse(auth.isBlockedFromWebApp(request("GET", "/", "application/json"), "phone1"));
        assertFalse(auth.isBlockedFromWebApp(request("GET", "/", null), "phone1"));
    }


    @Test
    public void nodesWithoutAccessControlOrFileServerAreNotTouched() throws Exception
    {
        assertFalse(authenticator(false, true).isBlockedFromWebApp(request("GET", "/", "text/html"), "phone1"));
        assertFalse(authenticator(true, false).isBlockedFromWebApp(request("GET", "/", "text/html"), "phone1"));
    }


    private BasicSessionAuthenticator authenticator(boolean accessControl, boolean withFileServer) throws Exception
    {
        IPermission fileServer = permission("fileserver[af72442c]");
        IPermission bucket = permission("bucketservice[b1]");
        List<IPermission> perms = withFileServer ? List.of(bucket, fileServer) : List.of(bucket);
        ISecurityManager sm = (ISecurityManager) Proxy.newProxyInstance(
            ISecurityManager.class.getClassLoader(),
            new Class<?>[] {ISecurityManager.class},
            (proxy, method, args) -> {
                switch (method.getName()) {
                    case "isAccessControlEnabled": return accessControl;
                    case "getUserInfo": {
                        UserConfig u = new UserConfig();
                        u.userID = (String) args[0];
                        return u;
                    }
                    case "getAllModulePermissions": return perms;
                    case "isAuthorized": {
                        IUserInfo user = (IUserInfo) args[0];
                        IPermissionPath path = (IPermissionPath) args[1];
                        String name = ((java.util.Deque<?>) path).peekLast() instanceof IPermission
                            ? ((IPermission) ((java.util.Deque<?>) path).peekLast()).getName() : "";
                        // phone1 only gets the bucket; viewer1 gets the file server too
                        return name.startsWith("bucketservice[") || WEB_USERS.contains(user.getId());
                    }
                    default: return null;
                }
            });
        return new BasicSessionAuthenticator(new BasicSessionConfig(), null, sm,
            temp.newFolder().toPath().resolve("identity.json"),
            LoggerFactory.getLogger(NoWebAccessPageTest.class));
    }


    private static IPermission permission(String name)
    {
        return (IPermission) Proxy.newProxyInstance(
            IPermission.class.getClassLoader(),
            new Class<?>[] {IPermission.class},
            (proxy, method, args) -> {
                switch (method.getName()) {
                    case "getName": case "getFullName": case "getLabel": return name;
                    case "getChildren": return Map.of();
                    case "hashCode": return name.hashCode();
                    case "equals": return proxy == args[0];
                    case "toString": return name;
                    default: return null;
                }
            });
    }


    private static HttpServletRequest request(String method, String uriWithQuery, String accept)
    {
        String uri = uriWithQuery.contains("?") ? uriWithQuery.substring(0, uriWithQuery.indexOf('?')) : uriWithQuery;
        return (HttpServletRequest) Proxy.newProxyInstance(
            HttpServletRequest.class.getClassLoader(),
            new Class<?>[] {HttpServletRequest.class},
            (proxy, m, args) -> {
                switch (m.getName()) {
                    case "getMethod": return method;
                    case "getRequestURI": return uri;
                    case "getContextPath": return uri.startsWith("/sensorhub") ? "/sensorhub" : "";
                    case "getHeader": return "Accept".equalsIgnoreCase((String) args[0]) ? accept : null;
                    default: return null;
                }
            });
    }
}
