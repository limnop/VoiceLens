package com.voicelens;

import org.junit.Test;

import java.time.Instant;

import okhttp3.Request;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public final class CloudBalanceApiTest {
    @Test public void signsTheDocumentedBalanceRequest() throws Exception {
        Request request = CloudBalanceApi.request(CloudBalanceApi.Site.CHINA,
                "testAccessKeyId", "fake-unit-test-secret", Instant.parse("2026-01-02T03:04:05.123Z"),
                "fixed-test-nonce");
        assertEquals("https://business.aliyuncs.com/", request.url().toString());
        assertEquals("POST", request.method());
        assertEquals("QueryAccountBalance", request.header("x-acs-action"));
        assertEquals("2026-01-02T03:04:05Z", request.header("x-acs-date"));
        assertEquals("ACS3-HMAC-SHA256 Credential=testAccessKeyId,"
                        + "SignedHeaders=host;x-acs-action;x-acs-content-sha256;x-acs-date;"
                        + "x-acs-signature-nonce;x-acs-version,"
                        + "Signature=9527b00290ead7ae3765eee1859c7b117e4d20889a0ef82d86406ff46d96cda4",
                request.header("Authorization"));
    }

    @Test public void internationalSiteSignsItsOwnHost() throws Exception {
        Request request = CloudBalanceApi.request(CloudBalanceApi.Site.INTERNATIONAL,
                "testAccessKeyId", "fake-unit-test-secret", Instant.parse("2026-01-02T03:04:05Z"),
                "fixed-test-nonce");
        assertEquals("business.ap-southeast-1.aliyuncs.com", request.header("host"));
        assertEquals("business.ap-southeast-1.aliyuncs.com", request.url().host());
        assertTrue(request.url().isHttps());
    }
}
