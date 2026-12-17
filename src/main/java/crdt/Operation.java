package crdt;

public class Operation {

    public enum Type { INSERT, DELETE, RESTORE, FORMAT }

    public enum Attr { BOLD, ITALIC }

    public Type        type;
    public CharacterId charId;
    public CharacterId parentId;
    public CharacterId opId;        // fresh id from the Lamport clock; higher wins
    public char        value;
    public boolean     bold;        // INSERT: initial format
    public boolean     italic;
    public int         author;      // INSERT: userId of the creator
    public CharacterId origin;      // INSERT: original char when this is a split/merge copy (else null)
    public String      group;       // id of the user action this op belongs to (undo groups remote ops by it)
    public Attr        attr;        // FORMAT
    public boolean     attrValue;   // FORMAT: explicit true/false, never a toggle
    public transient boolean prevValue;   // FORMAT: value before this op, recorded at first apply
    public transient boolean prevRecorded;

    public Operation(Type type, CharacterId charId, CharacterId parentId,
                     char value, boolean bold, boolean italic) {
        this.type     = type;
        this.charId   = charId;
        this.parentId = parentId;
        this.value    = value;
        this.bold     = bold;
        this.italic   = italic;
    }

    public static Operation insert(CharacterId charId, CharacterId parentId, char value) {
        return insert(charId, parentId, value, false, false);
    }

    public static Operation insert(CharacterId charId, CharacterId parentId, char value, boolean bold, boolean italic) {
        Operation op = new Operation(Type.INSERT, charId, parentId, value, bold, italic);
        op.opId = charId;
        return op;
    }

    public static Operation delete(CharacterId charId, CharacterId opId) {
        Operation op = new Operation(Type.DELETE, charId, null, '\0', false, false);
        op.opId = opId;
        return op;
    }

    public static Operation restore(CharacterId charId, CharacterId opId) {
        Operation op = new Operation(Type.RESTORE, charId, null, '\0', false, false);
        op.opId = opId;
        return op;
    }

    public static Operation format(CharacterId charId, Attr attr, boolean value, CharacterId opId) {
        Operation op = new Operation(Type.FORMAT, charId, null, '\0', false, false);
        op.attr = attr;
        op.attrValue = value;
        op.opId = opId;
        return op;
    }

    /** Independent copy (what the network does); transient apply-time fields start fresh. */
    public Operation copy() {
        Operation c = new Operation(type, charId, parentId, value, bold, italic);
        c.opId = opId;
        c.author = author;
        c.origin = origin;
        c.group = group;
        c.attr = attr;
        c.attrValue = attrValue;
        return c;
    }

    @Override
    public String toString() {
        switch (type) {
            case INSERT:
                return "INSERT{id=" + charId + ", parent=" + parentId + ", val='" + value + "'}";
            case DELETE:
                return "DELETE{id=" + charId + ", op=" + opId + "}";
            case RESTORE:
                return "RESTORE{id=" + charId + ", op=" + opId + "}";
            case FORMAT:
                return "FORMAT{id=" + charId + ", " + attr + "=" + attrValue + ", op=" + opId + "}";
            default:
                return "UNKNOWN";
        }
    }
}
