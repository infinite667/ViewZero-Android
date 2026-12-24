package org.chromium.support_lib_boundary;

/** A part of the interface that Android System WebView offers to apps. Only its name and these methods matter. */
public interface WebViewProviderBoundaryInterface { void addWebMessageListener(String name, String[] origins, java.lang.reflect.InvocationHandler listener); java.lang.reflect.InvocationHandler addDocumentStartJavaScript(String script, String[] origins); }
