package crdt;

/** One op the UI must send, in order. */
public class Outgoing {
    public enum Kind { CHAR, BLOCK }

    public final Kind kind;
    public final BlockId blockId;
    public final Operation charOp;
    public final BlockOperation blockOp;

    private Outgoing(Kind kind, BlockId blockId, Operation charOp, BlockOperation blockOp) {
        this.kind = kind;
        this.blockId = blockId;
        this.charOp = charOp;
        this.blockOp = blockOp;
    }

    public static Outgoing ofChar(BlockId blockId, Operation op) {
        return new Outgoing(Kind.CHAR, blockId, op, null);
    }

    public static Outgoing ofBlock(BlockOperation op) {
        return new Outgoing(Kind.BLOCK, op.blockId, null, op);
    }
}
