package com.king.esb.admin.web;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URLDecoder;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Wraps a request whose body has already been read into memory, replaying the cached bytes from
 * {@link #getInputStream()} / {@link #getReader()} any number of times. Parameter access never
 * touches the underlying request: Servlet containers parse {@code x-www-form-urlencoded} bodies
 * exactly once, on first parameter access, consuming the stream — so letting the container parse
 * parameters would leave nothing to forward. Query parameters are parsed from the query string
 * and form fields from the cached bytes, preserving the gateway's existing "form fields appear
 * as parameters" behaviour while the original bytes stay available for forwarding.
 */
public final class CachedBodyRequestWrapper extends HttpServletRequestWrapper {

    private final byte[] body;
    private volatile Map<String, String[]> parameters;

    public CachedBodyRequestWrapper(HttpServletRequest request, byte[] body) {
        super(request);
        this.body = body.clone();
    }

    /** The cached raw body (defensive copy on input; callers must not mutate the result). */
    public byte[] body() {
        return body;
    }

    @Override
    public ServletInputStream getInputStream() {
        ByteArrayInputStream buffer = new ByteArrayInputStream(body);
        return new ServletInputStream() {
            @Override
            public int read() {
                return buffer.read();
            }

            @Override
            public int available() throws IOException {
                return buffer.available();
            }

            @Override
            public boolean isFinished() {
                return buffer.available() == 0;
            }

            @Override
            public boolean isReady() {
                return true;
            }

            @Override
            public void setReadListener(ReadListener listener) {
                throw new UnsupportedOperationException("async read is not supported");
            }
        };
    }

    @Override
    public BufferedReader getReader() {
        String charset = getCharacterEncoding() != null ? getCharacterEncoding()
                : StandardCharsets.ISO_8859_1.name();
        return new BufferedReader(new InputStreamReader(getInputStream(), Charset.forName(charset)));
    }

    @Override
    public int getContentLength() {
        return body.length;
    }

    @Override
    public long getContentLengthLong() {
        return body.length;
    }

    @Override
    public Map<String, String[]> getParameterMap() {
        Map<String, String[]> snapshot = parameters;
        if (snapshot == null) {
            synchronized (this) {
                snapshot = parameters;
                if (snapshot == null) {
                    snapshot = parseParameters();
                    parameters = snapshot;
                }
            }
        }
        return snapshot;
    }

    @Override
    public String getParameter(String name) {
        String[] values = getParameterMap().get(name);
        return values != null && values.length > 0 ? values[0] : null;
    }

    @Override
    public String[] getParameterValues(String name) {
        return getParameterMap().get(name);
    }

    @Override
    public Enumeration<String> getParameterNames() {
        return Collections.enumeration(getParameterMap().keySet());
    }

    private Map<String, String[]> parseParameters() {
        Map<String, List<String>> collected = new LinkedHashMap<>();
        parseEncoded(getQueryString(), collected);
        if (isFormPost()) {
            String charset = getCharacterEncoding() != null ? getCharacterEncoding()
                    : StandardCharsets.UTF_8.name();
            parseEncoded(new String(body, Charset.forName(charset)), collected);
        }
        Map<String, String[]> result = new LinkedHashMap<>();
        collected.forEach((name, values) -> result.put(name, values.toArray(String[]::new)));
        return Collections.unmodifiableMap(result);
    }

    private boolean isFormPost() {
        String contentType = getContentType();
        return contentType != null
                && contentType.toLowerCase().startsWith("application/x-www-form-urlencoded");
    }

    private static void parseEncoded(String encoded, Map<String, List<String>> target) {
        if (encoded == null || encoded.isEmpty()) {
            return;
        }
        for (String pair : encoded.split("&")) {
            int separator = pair.indexOf('=');
            String name = decode(separator >= 0 ? pair.substring(0, separator) : pair);
            if (name.isEmpty()) {
                continue;
            }
            String value = decode(separator >= 0 ? pair.substring(separator + 1) : "");
            target.computeIfAbsent(name, key -> new ArrayList<>()).add(value);
        }
    }

    private static String decode(String value) {
        try {
            return URLDecoder.decode(value, StandardCharsets.UTF_8);
        } catch (IllegalArgumentException malformed) {
            return value; // keep malformed input as-is rather than failing the request
        }
    }
}
