package com.voicelens;

import org.json.JSONException;
import org.json.JSONObject;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.TreeMap;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

import okhttp3.Request;
import okhttp3.RequestBody;

final class CloudBalanceApi {
    private static final String ACTION = "QueryAccountBalance";
    private static final String VERSION = "2017-12-14";
    private static final String ALGORITHM = "ACS3-HMAC-SHA256";

    enum Site {
        CHINA("中国站", "business.aliyuncs.com"),
        INTERNATIONAL("国际站", "business.ap-southeast-1.aliyuncs.com");

        final String label;
        final String host;

        Site(String label, String host) {
            this.label = label;
            this.host = host;
        }
    }

    record CashBalance(BigDecimal amount, String currency) {}

    static Request request(Site site, String accessKeyId, String secret, Instant now, String nonce)
            throws GeneralSecurityException {
        byte[] payload = new byte[0];
        String payloadHash = sha256(payload);
        Map<String, String> headers = new TreeMap<>();
        headers.put("host", site.host);
        headers.put("x-acs-action", ACTION);
        headers.put("x-acs-content-sha256", payloadHash);
        headers.put("x-acs-date", now.truncatedTo(ChronoUnit.SECONDS).toString());
        headers.put("x-acs-signature-nonce", nonce);
        headers.put("x-acs-version", VERSION);

        StringBuilder canonicalHeaders = new StringBuilder();
        headers.forEach((name, value) -> canonicalHeaders.append(name).append(':').append(value).append('\n'));
        String signedHeaders = String.join(";", headers.keySet());
        String canonicalRequest = "POST\n/\n\n" + canonicalHeaders + "\n" + signedHeaders + "\n" + payloadHash;
        String toSign = ALGORITHM + "\n" + sha256(canonicalRequest.getBytes(StandardCharsets.UTF_8));
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String signature = hex(mac.doFinal(toSign.getBytes(StandardCharsets.UTF_8)));

        Request.Builder builder = new Request.Builder().url("https://" + site.host + "/")
                .post(RequestBody.create(payload, null))
                .header("Accept", "application/json")
                .header("Authorization", ALGORITHM + " Credential=" + accessKeyId
                        + ",SignedHeaders=" + signedHeaders + ",Signature=" + signature);
        headers.forEach(builder::header);
        return builder.build();
    }

    static CashBalance parse(JSONObject response) throws JSONException {
        if (!response.optBoolean("Success")) throw new JSONException("Balance query rejected");
        JSONObject data = response.getJSONObject("Data");
        String currency = data.getString("Currency");
        if (!currency.matches("[A-Z]{3}")) throw new JSONException("Missing balance currency");
        return new CashBalance(new BigDecimal(data.getString("AvailableCashAmount")), currency);
    }

    private static String sha256(byte[] value) throws GeneralSecurityException {
        return hex(MessageDigest.getInstance("SHA-256").digest(value));
    }

    private static String hex(byte[] bytes) {
        char[] digits = "0123456789abcdef".toCharArray();
        StringBuilder output = new StringBuilder(bytes.length * 2);
        for (byte value : bytes) {
            output.append(digits[(value & 0xf0) >>> 4]).append(digits[value & 0x0f]);
        }
        return output.toString();
    }
}
