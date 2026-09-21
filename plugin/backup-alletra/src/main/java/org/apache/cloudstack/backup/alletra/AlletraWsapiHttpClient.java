// Licensed to the Apache Software Foundation (ASF) under one
// or more contributor license agreements.  See the NOTICE file
// distributed with this work for additional information
// regarding copyright ownership.  The ASF licenses this file
// to you under the Apache License, Version 2.0 (the
// "License"); you may not use this file except in compliance
// with the License.  You may obtain a copy of the License at
//
//   http://www.apache.org/licenses/LICENSE-2.0
//
// Unless required by applicable law or agreed to in writing,
// software distributed under the License is distributed on an
// "AS IS" BASIS, WITHOUT WARRANTIES OR CONDITIONS OF ANY
// KIND, either express or implied.  See the License for the
// specific language governing permissions and limitations
// under the License.
package org.apache.cloudstack.backup.alletra;

import java.io.IOException;
import java.io.InputStream;
import java.security.KeyManagementException;
import java.security.KeyStoreException;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.Map;

import javax.net.ssl.SSLContext;

import org.apache.http.Header;
import org.apache.http.client.config.RequestConfig;
import org.apache.http.client.methods.CloseableHttpResponse;
import org.apache.http.client.methods.HttpDelete;
import org.apache.http.client.methods.HttpGet;
import org.apache.http.client.methods.HttpPost;
import org.apache.http.client.methods.HttpPut;
import org.apache.http.client.methods.HttpRequestBase;
import org.apache.http.conn.ssl.NoopHostnameVerifier;
import org.apache.http.conn.ssl.TrustAllStrategy;
import org.apache.http.entity.ContentType;
import org.apache.http.entity.StringEntity;
import org.apache.http.impl.client.CloseableHttpClient;
import org.apache.http.impl.client.HttpClients;
import org.apache.http.ssl.SSLContextBuilder;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import com.cloud.utils.exception.CloudRuntimeException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * WSAPI session helper copied in spirit from the Alletra volume adapter:
 * POST /credentials, {@code X-HP3PAR-WSAPI-SessionKey}, skip TLS by default.
 * Does not use host-set {@code cs-nodes} and does not depend on that JAR.
 */
public class AlletraWsapiHttpClient implements AlletraWsapiClient {
    public static final String API_USERNAME_KEY = "api_username";
    public static final String API_PASSWORD_KEY = "api_password";
    public static final String API_URL_KEY = "api_url";
    public static final String API_SKIP_TLS_KEY = "api_skiptlsvalidation";
    public static final String CPG_KEY = "cpg";
    public static final String SNAP_CPG_KEY = "snapCpg";

    private static final Logger LOGGER = LogManager.getLogger(AlletraWsapiHttpClient.class);
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final long KEY_TTL_MS = 14L * 60L * 1000L;
    private static final int CONNECT_TIMEOUT_MS = 60 * 1000;

    private final String canonicalUrl;
    private final String baseUrl;
    private final String username;
    private final String password;
    private final boolean skipTls;
    private final CloseableHttpClient http;
    private String sessionKey;
    private long keyExpiration;

    public AlletraWsapiHttpClient(String apiUrl, String username, String password, boolean skipTls) {
        this.canonicalUrl = AlletraNaming.canonicalApiUrl(apiUrl);
        this.baseUrl = this.canonicalUrl;
        this.username = username;
        this.password = password;
        this.skipTls = skipTls;
        this.http = buildClient(skipTls);
        login();
    }

    public static AlletraWsapiHttpClient fromPoolDetails(Map<String, String> details) {
        if (details == null) {
            throw new CloudRuntimeException("storage pool details are missing Alletra WSAPI credentials");
        }
        String url = details.get(API_URL_KEY);
        String user = details.get(API_USERNAME_KEY);
        String pass = details.get(API_PASSWORD_KEY);
        if (url == null || user == null || pass == null) {
            throw new CloudRuntimeException("storage pool details must include api_url, api_username, api_password");
        }
        String skip = details.get(API_SKIP_TLS_KEY);
        boolean skipTls = skip == null || Boolean.parseBoolean(skip);
        return new AlletraWsapiHttpClient(url, user, pass, skipTls);
    }

    @Override
    public String canonicalUrl() {
        return canonicalUrl;
    }

    @Override
    public JsonNode get(String path) {
        refreshSession();
        HttpGet req = new HttpGet(url(path));
        auth(req);
        return execute(req, true);
    }

    @Override
    public Result post(String path, Object body) {
        refreshSession();
        HttpPost req = new HttpPost(url(path));
        auth(req);
        attach(req, body);
        return executeWithLocation(req);
    }

    @Override
    public Result put(String path, Object body) {
        refreshSession();
        HttpPut req = new HttpPut(url(path));
        auth(req);
        attach(req, body);
        return executeWithLocation(req);
    }

    @Override
    public void delete(String path) {
        refreshSession();
        HttpDelete req = new HttpDelete(url(path));
        auth(req);
        try (CloseableHttpResponse response = http.execute(req)) {
            int status = response.getStatusLine().getStatusCode();
            // 404/400: already gone (same as the volume adapter)
            if (status == 200 || status == 201 || status == 404 || status == 400) {
                return;
            }
            throw httpError("DELETE", path, status, readBody(response));
        } catch (IOException e) {
            throw new CloudRuntimeException("WSAPI DELETE " + path + " failed", e);
        }
    }

    @Override
    public void close() {
        if (sessionKey != null) {
            try {
                HttpDelete req = new HttpDelete(url("/credentials/" + sessionKey));
                req.addHeader("Accept", "application/json");
                req.addHeader("X-HP3PAR-WSAPI-SessionKey", sessionKey);
                http.execute(req).close();
            } catch (Exception e) {
                LOGGER.debug("WSAPI logout failed: {}", e.getMessage());
            }
            sessionKey = null;
        }
        try {
            http.close();
        } catch (IOException e) {
            LOGGER.debug("WSAPI HTTP client close failed: {}", e.getMessage());
        }
    }

    private synchronized void login() {
        HttpPost req = new HttpPost(url("/credentials"));
        req.addHeader("Content-Type", "application/json");
        req.addHeader("Accept", "application/json");
        Map<String, String> body = new HashMap<String, String>();
        body.put("user", username);
        body.put("password", password);
        attach(req, body);
        try (CloseableHttpResponse response = http.execute(req)) {
            int status = response.getStatusLine().getStatusCode();
            JsonNode json = readBody(response);
            if (status == 200 || status == 201) {
                if (json == null || json.get("key") == null) {
                    throw new CloudRuntimeException("WSAPI login to " + baseUrl + " returned no session key");
                }
                sessionKey = json.get("key").asText();
                keyExpiration = System.currentTimeMillis() + KEY_TTL_MS;
                return;
            }
            throw httpError("POST", "/credentials", status, json);
        } catch (IOException e) {
            throw new CloudRuntimeException("WSAPI login to " + baseUrl + " failed", e);
        }
    }

    private synchronized void refreshSession() {
        if (sessionKey == null || System.currentTimeMillis() >= keyExpiration) {
            login();
        }
    }

    private String url(String path) {
        if (path == null || path.isEmpty()) {
            return baseUrl;
        }
        return path.startsWith("/") ? baseUrl + path : baseUrl + "/" + path;
    }

    private void auth(HttpRequestBase req) {
        req.addHeader("Content-Type", "application/json");
        req.addHeader("Accept", "application/json");
        req.addHeader("X-HP3PAR-WSAPI-SessionKey", sessionKey);
    }

    private void attach(HttpPost req, Object body) {
        req.setEntity(new StringEntity(writeJson(body), ContentType.APPLICATION_JSON));
    }

    private void attach(HttpPut req, Object body) {
        req.setEntity(new StringEntity(writeJson(body), ContentType.APPLICATION_JSON));
    }

    private String writeJson(Object body) {
        try {
            return body == null ? "{}" : MAPPER.writeValueAsString(body);
        } catch (IOException e) {
            throw new CloudRuntimeException("Failed to encode WSAPI request body", e);
        }
    }

    private JsonNode execute(HttpRequestBase req, boolean notFoundIsNull) {
        try (CloseableHttpResponse response = http.execute(req)) {
            int status = response.getStatusLine().getStatusCode();
            JsonNode json = readBody(response);
            if (status == 200 || status == 201) {
                return json;
            }
            if (notFoundIsNull && status == 404) {
                return null;
            }
            throw httpError(req.getMethod(), req.getURI().getPath(), status, json);
        } catch (CloudRuntimeException e) {
            throw e;
        } catch (IOException e) {
            throw new CloudRuntimeException("WSAPI " + req.getMethod() + " " + req.getURI() + " failed", e);
        }
    }

    private Result executeWithLocation(HttpRequestBase req) {
        try (CloseableHttpResponse response = http.execute(req)) {
            int status = response.getStatusLine().getStatusCode();
            JsonNode json = readBody(response);
            if (status == 200 || status == 201 || status == 202) {
                Header loc = response.getFirstHeader("Location");
                return new Result(json, loc == null ? null : loc.getValue());
            }
            throw httpError(req.getMethod(), req.getURI().getPath(), status, json);
        } catch (CloudRuntimeException e) {
            throw e;
        } catch (IOException e) {
            throw new CloudRuntimeException("WSAPI " + req.getMethod() + " " + req.getURI() + " failed", e);
        }
    }

    private JsonNode readBody(CloseableHttpResponse response) {
        if (response.getEntity() == null) {
            return null;
        }
        try (InputStream in = response.getEntity().getContent()) {
            if (in == null) {
                return null;
            }
            return MAPPER.readTree(in);
        } catch (IOException e) {
            LOGGER.debug("WSAPI response body was not JSON: {}", e.getMessage());
            return null;
        }
    }

    private CloudRuntimeException httpError(String method, String path, int status, JsonNode body) {
        String payload = body == null ? "" : body.toString();
        return new CloudRuntimeException("WSAPI " + method + " " + path + " failed HTTP " + status + " " + payload);
    }

    private static CloseableHttpClient buildClient(boolean skipTls) {
        RequestConfig config = RequestConfig.custom()
                .setConnectTimeout(CONNECT_TIMEOUT_MS)
                .setConnectionRequestTimeout(CONNECT_TIMEOUT_MS)
                .setSocketTimeout(CONNECT_TIMEOUT_MS)
                .build();
        try {
            if (!skipTls) {
                return HttpClients.custom().setDefaultRequestConfig(config).build();
            }
            SSLContext ssl = new SSLContextBuilder().loadTrustMaterial(null, TrustAllStrategy.INSTANCE).build();
            return HttpClients.custom()
                    .setDefaultRequestConfig(config)
                    .setSSLContext(ssl)
                    .setSSLHostnameVerifier(NoopHostnameVerifier.INSTANCE)
                    .build();
        } catch (KeyManagementException | NoSuchAlgorithmException | KeyStoreException e) {
            throw new CloudRuntimeException("Failed to create WSAPI HTTP client", e);
        }
    }
}
