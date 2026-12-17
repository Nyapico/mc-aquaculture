package net.domcraft.aquaculture;

import java.util.UUID;

/** Immutable persisted state; pending operations are never automatically replayed. */
public record Unit(UUID id, UUID owner, UUID world, int x, int y, int z,
                   State state, String species, int stock, long elapsedTicks,
                   UUID operation, String operationDetails) {
    public enum State { EMPTY, ACTIVE, RECOVERY_REQUIRED, FINALIZED_PENDING_ACK }
    public static final long PERIOD_TICKS = 12000;
    public static final int CAPACITY = 16;
    public Unit {
        if (id == null || owner == null || world == null || state == null || species == null || operationDetails == null)
            throw new IllegalArgumentException("Incomplete unit");
        if (stock < 0 || stock > CAPACITY || elapsedTicks < 0 || elapsedTicks >= PERIOD_TICKS)
            throw new IllegalArgumentException("Invalid stock/progress");
        if (state == State.EMPTY && (!species.isEmpty() || stock!=0 || elapsedTicks!=0))
            throw new IllegalArgumentException("Empty unit has production state");
        if (state == State.ACTIVE && species.isBlank()) throw new IllegalArgumentException("Active unit has no species");
        if ((state == State.RECOVERY_REQUIRED || state == State.FINALIZED_PENDING_ACK) && operation == null) throw new IllegalArgumentException("Recovery lacks operation");
        if (state != State.RECOVERY_REQUIRED && state != State.FINALIZED_PENDING_ACK && (operation != null || !operationDetails.isEmpty()))
            throw new IllegalArgumentException("Committed unit has pending operation");
    }
    public String position() { return world + ":" + x + ":" + y + ":" + z; }
    public Unit pending(String details) {
        return new Unit(id,owner,world,x,y,z,State.RECOVERY_REQUIRED,species,stock,elapsedTicks,UUID.randomUUID(),details);
    }
    public Unit registered(String fish) {
        return new Unit(id,owner,world,x,y,z,State.ACTIVE,fish,0,0,null,"");
    }
    public Unit claimed() {
        return new Unit(id,owner,world,x,y,z,State.ACTIVE,species,0,elapsedTicks,null,"");
    }
    public Unit tick() {
        if (state != State.ACTIVE) return this;
        if (stock >= CAPACITY) {
            return elapsedTicks == 0 ? this : new Unit(id,owner,world,x,y,z,state,species,stock,0,null,"");
        }
        long next = elapsedTicks + 20;
        int amount = stock;
        if (next >= PERIOD_TICKS) { next = 0; amount++; }
        return new Unit(id,owner,world,x,y,z,state,species,amount,next,null,"");
    }
}

/** Legacy grant records retained only for schema2 read/write compatibility. */
record Grant(UUID id,UUID owner,State state,String evidence) {
    enum State { RECOVERY_REQUIRED, FINALIZED_PENDING_ACK, FINALIZED }
    Grant { if(id==null || owner==null || state==null || evidence==null)throw new IllegalArgumentException("Incomplete grant"); }
}
