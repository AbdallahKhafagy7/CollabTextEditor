package crdt;

public class BlockNode {
    public static final BlockId NO_OP = new BlockId(0, LocalClock.ZERO);

    public final BlockId id;
    public BlockId slot;      
    public BlockId slotOp;   
    public boolean deleted;
    public BlockId delOp; 
    public final CharacterCRDT CharacterCRDT;

    public BlockNode(BlockId id, BlockId slot) {
        this.id = id;
        this.slot = slot;
        this.slotOp = id;
        this.deleted = false;
        this.delOp = NO_OP;
        this.CharacterCRDT = new CharacterCRDT();
    }

    @Override
    public String toString() {
        return "Block{id=" + id + ", slot=" + slot + ", deleted=" + deleted + "}";
    }
}
