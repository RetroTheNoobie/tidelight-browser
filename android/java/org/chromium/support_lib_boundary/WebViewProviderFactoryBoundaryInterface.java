// The part of this interface of the Chromium project that Tidelight calls. Android System WebView looks it up by name.
// Copyright The Chromium Authors, BSD license, see android/assets/licenses.txt.
package org.chromium.support_lib_boundary;

import android.webkit.WebView;
import java.lang.reflect.InvocationHandler;

public interface WebViewProviderFactoryBoundaryInterface {
    InvocationHandler createWebView(WebView webview);

    String[] getSupportedFeatures();

    InvocationHandler getProfileStore();
}
