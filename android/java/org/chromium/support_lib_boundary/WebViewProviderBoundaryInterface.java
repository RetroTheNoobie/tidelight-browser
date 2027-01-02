// The part of this interface of the Chromium project that Tidelight calls. Android System WebView looks it up by name.
// Copyright The Chromium Authors, BSD license, see android/assets/licenses.txt.
package org.chromium.support_lib_boundary;

import java.lang.reflect.InvocationHandler;

public interface WebViewProviderBoundaryInterface {
    InvocationHandler addDocumentStartJavaScript(String script, String[] allowedOriginRules);

    void setProfile(String profileName);

    void setAudioMuted(boolean muted);
}
