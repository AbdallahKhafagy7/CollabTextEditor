package crdt;

public class BlockOperation {

    public enum Type {
        INSERT_BLOCK,   
        DELETE_BLOCK,   
        RESTORE_BLOCK,  
        MOVE            
    }

    public Type type;
    public BlockId blockId;
    public BlockId parentSlot;
    public BlockId opId;
    public String group;                 // id of the user action this op belongs to
    public transient BlockId prevSlot;   

    public BlockOperation() { }

    public static BlockOperation insert(BlockId blockId, BlockId parentSlot) {
        BlockOperation op = new BlockOperation();
        op.type = Type.INSERT_BLOCK;
        op.blockId = blockId;
        op.parentSlot = parentSlot;
        op.opId = blockId;
        return op;
    }

    public static BlockOperation delete(BlockId blockId, BlockId opId) {
        BlockOperation op = new BlockOperation();
        op.type = Type.DELETE_BLOCK;
        op.blockId = blockId;
        op.opId = opId;
        return op;
    }

    public static BlockOperation restore(BlockId blockId, BlockId opId) {
        BlockOperation op = new BlockOperation();
        op.type = Type.RESTORE_BLOCK;
        op.blockId = blockId;
        op.opId = opId;
        return op;
    }

    public static BlockOperation move(BlockId blockId, BlockId parentSlot, BlockId opId) {
        BlockOperation op = new BlockOperation();
        op.type = Type.MOVE;
        op.blockId = blockId;
        op.parentSlot = parentSlot;
        op.opId = opId;
        return op;
    }

    public BlockOperation copy() {
        BlockOperation c = new BlockOperation();
        c.type = type;
        c.blockId = blockId;
        c.parentSlot = parentSlot;
        c.opId = opId;
        c.group = group;
        return c;
    }

    @Override
    public String toString() {
        return type + "{block=" + blockId + ", parentSlot=" + parentSlot + ", op=" + opId + "}";
    }
}
