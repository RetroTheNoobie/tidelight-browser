package io.github.retrothenoobie.tidelight;

import android.os.Build;
import android.util.Log;
import android.webkit.CookieManager;
import android.webkit.ServiceWorkerController;
import android.webkit.WebStorage;
import android.webkit.WebView;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;
import org.chromium.support_lib_boundary.ProfileBoundaryInterface;
import org.chromium.support_lib_boundary.ProfileStoreBoundaryInterface;
import org.chromium.support_lib_boundary.ScriptHandlerBoundaryInterface;
import org.chromium.support_lib_boundary.WebViewProviderBoundaryInterface;
import org.chromium.support_lib_boundary.WebViewProviderFactoryBoundaryInterface;

/**
 * What Android System WebView can do beyond the classes of Android. This is the same door that the library
 * androidx.webkit uses; an old WebView has less behind it, and then the answer is false.
 */
final class Engine {
    private static WebViewProviderFactoryBoundaryInterface factory;
    private static Set<String> features;

    private Engine() {}

    static <T> T as(Class<T> type, InvocationHandler handler) {
        return handler == null ? null : type.cast(Proxy.newProxyInstance(Engine.class.getClassLoader(), new Class<?>[] {type}, handler));
    }

    /** Needs a WebView to exist, or to have existed. */
    static boolean can(String feature) {
        if (features == null) {
            features = Collections.emptySet();
            try {
                ClassLoader loader;
                if (Build.VERSION.SDK_INT >= 28) {
                    loader = WebView.getWebViewClassLoader();
                } else {
                    Method get = WebView.class.getDeclaredMethod("getFactory");
                    get.setAccessible(true);
                    loader = get.invoke(null).getClass().getClassLoader();
                }
                Object handler = Class.forName("org.chromium.support_lib_glue.SupportLibReflectionUtil", false, loader)
                        .getDeclaredMethod("createWebViewProviderFactory").invoke(null);
                factory = as(WebViewProviderFactoryBoundaryInterface.class, (InvocationHandler) handler);
                Set<String> found = new HashSet<>();
                for (String each : factory.getSupportedFeatures()) found.add(each.replaceAll(":\\d+$", ""));
                features = found;
            } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
                Log.w("Tidelight", "This WebView offers nothing more", e);
            }
        }
        return features.contains(feature);
    }

    static WebViewProviderFactoryBoundaryInterface factory() {
        return factory;
    }

    static WebViewProviderBoundaryInterface of(WebView web) {
        return as(WebViewProviderBoundaryInterface.class, factory.createWebView(web));
    }

    static boolean hasStartScripts() {
        return can("DOCUMENT_START_SCRIPT");
    }

    /** Runs a script before those of every page and frame, from the next page on. Returns what takes it away again. */
    static Runnable atStart(WebView web, String script) {
        if (script.isEmpty() || !hasStartScripts()) return null;
        try {
            ScriptHandlerBoundaryInterface added = as(ScriptHandlerBoundaryInterface.class,
                    of(web).addDocumentStartJavaScript(script, new String[] {"*"}));
            return added::remove;
        } catch (RuntimeException e) {
            Log.w("Tidelight", "The start script was refused", e);
            return null;
        }
    }

    /** Whether workspaces can have sign-ins of their own. */
    static boolean hasProfiles() {
        return can("MULTI_PROFILE");
    }

    /** Before anything else is done with it. False if the page must not be opened, as it would use the wrong sign-ins. */
    static boolean setProfile(WebView web, String name) {
        if (name.isEmpty()) return true;
        if (!hasProfiles()) return false;
        try {
            profile(name);
            of(web).setProfile(name);
            return true;
        } catch (RuntimeException e) {
            Log.w("Tidelight", "The place for cookies was refused", e);
            return false;
        }
    }

    private static ProfileBoundaryInterface profile(String name) {
        ProfileStoreBoundaryInterface store = as(ProfileStoreBoundaryInterface.class, factory.getProfileStore());
        return as(ProfileBoundaryInterface.class, store.getOrCreateProfile(name));
    }

    /** The cookies of the open workspace. */
    static CookieManager cookies() {
        String name = Core.jar();
        return name.isEmpty() || !hasProfiles() ? CookieManager.getInstance() : profile(name).getCookieManager();
    }

    static ServiceWorkerController workers(String name) {
        return name.isEmpty() || !hasProfiles() ? ServiceWorkerController.getInstance() : profile(name).getServiceWorkerController();
    }

    /** Cookies and site data of a workspace, or of the common place. */
    static void empty(String name) {
        boolean common = name.isEmpty() || !hasProfiles();
        CookieManager cookies = common ? CookieManager.getInstance() : profile(name).getCookieManager();
        cookies.removeAllCookies(null);
        cookies.flush();
        (common ? WebStorage.getInstance() : profile(name).getWebStorage()).deleteAllData();
    }

    static boolean mute(WebView web, boolean muted) {
        if (!can("MUTE_AUDIO")) return false;
        of(web).setAudioMuted(muted);
        return true;
    }
}
