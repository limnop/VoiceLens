package com.voicelens;

import org.json.JSONException;
import org.json.JSONObject;

record ConversationFrame(String status, ConversationTracker.Frame reply) {
    static final String OK = "ok";
    static final String RETRY = "retry";
    static final String LEFT = "left";
    static final String FAILED = "failed";
    static final String BUSY = "busy";

    static ConversationFrame decode(String encoded) {
        if (encoded == null) return new ConversationFrame(FAILED, null);
        if (!encoded.startsWith("{")) return new ConversationFrame(encoded, null);
        try {
            JSONObject value = new JSONObject(encoded);
            return new ConversationFrame(OK, new ConversationTracker.Frame(
                    value.getBoolean("generating"), value.getString("streaming"), value.getInt("streamingId"),
                    value.getString("completed"), value.getInt("completedId")));
        } catch (JSONException error) {
            return new ConversationFrame(FAILED, null);
        }
    }

    static String encode(ConversationTracker.Frame reply) throws JSONException {
        return new JSONObject()
                .put("generating", reply.generating())
                .put("streaming", reply.streamingReply())
                .put("streamingId", reply.streamingId())
                .put("completed", reply.completedReply())
                .put("completedId", reply.completedId())
                .toString();
    }
}
