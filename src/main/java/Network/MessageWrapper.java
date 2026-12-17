package Network;

import com.google.gson.JsonElement;

/** Wire envelope. No session/editor code travels in it: the server knows the sender by its WebSocket session. */
public class MessageWrapper {
    public String      kind;    // CHAR, BLOCK, PRESENCE, CURSOR, SESSION, SNAPSHOT, LIST, RENAME
    public JsonElement data;
    public String      blockId; // CHAR ops only

    public MessageWrapper() {}

    public MessageWrapper(String kind, Object data, String blockId) {
        this.kind    = kind;
        this.data    = (data instanceof JsonElement) ? (JsonElement) data
                : com.google.gson.JsonParser.parseString(new com.google.gson.Gson().toJson(data));
        this.blockId = blockId;
    }
}
