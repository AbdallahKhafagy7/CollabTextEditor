package crdt;

import java.util.ArrayList;
import java.util.List;

public class CharacterNode {

    public static final CharacterId NO_OP = new CharacterId(0, LocalClock.ZERO);

    public final CharacterId id;
    public final CharacterId parentId;
    public final char value;
    public int author;
    public CharacterId origin;   // split/merge copy: id of the original char (null = this is the original)
    public boolean deleted;
    public boolean bold;
    public boolean italic;
    // last-writer-wins stamps: a change applies only if its opId is higher
    public CharacterId delOp;
    public CharacterId boldOp;
    public CharacterId italicOp;
    public final List<CharacterNode> children;

    public CharacterNode(CharacterId id, CharacterId parentId,
                         char value, boolean bold, boolean italic) {
        this.id       = id;
        this.parentId = parentId;
        this.value    = value;
        this.author   = 0;
        this.deleted  = false;
        this.bold     = bold;
        this.italic   = italic;
        this.delOp    = NO_OP;
        this.boldOp   = id;
        this.italicOp = id;
        this.children = new ArrayList<>();
    }

    /** Key shared by a char and all its split/merge copies. */
    public CharacterId key() {
        return origin != null ? origin : id;
    }

    public static CharacterNode createRoot() {
        CharacterId rootId = new CharacterId(0, LocalClock.ZERO);
        return new CharacterNode(rootId, null, '\0', false, false);
    }

    public boolean isRoot() {
        return parentId == null;
    }

    @Override
    public String toString() {
        return "Node{id=" + id + ", val='" + value + "', del=" + deleted + "}";
    }
}
