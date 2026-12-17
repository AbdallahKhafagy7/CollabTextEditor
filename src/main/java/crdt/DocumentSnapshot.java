package crdt;

import java.util.ArrayList;
import java.util.List;

public class DocumentSnapshot {

    public static class SlotRow {
        public BlockId id;
        public BlockId parent;
    }

    public static class BlockRow {
        public BlockId id;
        public BlockId slot;
        public BlockId slotOp;
        public boolean deleted;
        public BlockId delOp;
    }

    public static class CharRow {
        public BlockId blockId;
        public CharacterId id;
        public CharacterId parentId;
        public char value;
        public int author;
        public CharacterId origin;
        public boolean deleted;
        public boolean bold;
        public boolean italic;
        public CharacterId delOp;
        public CharacterId boldOp;
        public CharacterId italicOp;
    }

    public List<SlotRow> slots = new ArrayList<>();
    public List<BlockRow> blocks = new ArrayList<>();
    public List<CharRow> chars = new ArrayList<>();
}
