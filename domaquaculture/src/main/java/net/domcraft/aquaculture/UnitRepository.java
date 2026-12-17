package net.domcraft.aquaculture;

import java.io.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.util.*;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Single server durable snapshot. Any ambiguous write latches the repository closed. */
public final class UnitRepository implements AutoCloseable {
    private static final int MAGIC = 0x44514131;
    private static final int VERSION = 2;
    private final Path directory, file;
    private final FileChannel lockChannel;
    private final FileLock lock;
    private Map<UUID, Unit> units = Map.of();
    private Map<UUID, Grant> grants = Map.of();
    private boolean healthy = true;
    interface Faults { void at(String stage) throws IOException; }
    private final Faults faults;
    public UnitRepository(Path directory) throws IOException { this(directory,stage->{}); }
    UnitRepository(Path directory,Faults faults) throws IOException {
        this.faults=Objects.requireNonNull(faults);
        this.directory = directory;
        Files.createDirectories(directory);
        file = directory.resolve("units.bin");
        lockChannel = FileChannel.open(directory.resolve("units.lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        FileLock acquired;
        try { acquired = lockChannel.tryLock(); }
        catch (RuntimeException | IOException ex) { lockChannel.close(); throw new IOException("Cannot lock repository", ex); }
        if (acquired == null) { lockChannel.close(); throw new IOException("Repository already locked"); }
        lock = acquired;
        try {
            if (Files.exists(file)) load();
            else persist(Map.of(),Map.of());
        } catch (RuntimeException | IOException ex) {
            close(); throw new IOException("Repository validation failed; preserve existing data", ex);
        }
    }
    public boolean healthy() { return healthy; }
    public Collection<Unit> all() { return List.copyOf(units.values()); }
    Collection<Grant> grants(){return List.copyOf(grants.values());}
    Grant grant(UUID id){return grants.get(id);}
    boolean pendingGrant(UUID owner){return grants.values().stream().anyMatch(g->g.owner().equals(owner)&&g.state()!=Grant.State.FINALIZED);}
    void saveGrant(Grant grant)throws IOException {
        if(!healthy)throw new IOException("Repository outcome unknown");
        var next=new HashMap<>(grants);next.put(grant.id(),grant);validateGrants(next);
        try{persist(units,next);grants=Map.copyOf(next);}
        catch(IOException|RuntimeException ex){healthy=false;throw new IOException("Grant persistence uncertain",ex);}
    }
    private static void validateGrants(Map<UUID,Grant> candidate)throws IOException {
        if(candidate.size()>100000)throw new IOException("Too many grants");Set<UUID> pending=new HashSet<>();
        for(var entry:candidate.entrySet()){Grant g=entry.getValue();if(!entry.getKey().equals(g.id()) || (g.state()!=Grant.State.FINALIZED&&!pending.add(g.owner())))throw new IOException("Duplicate grant/pending owner");}
    }
    public Unit owner(UUID id) { return units.values().stream().filter(u -> u.owner().equals(id)).findFirst().orElse(null); }
    public Unit position(UUID world, int x, int y, int z) {
        return units.values().stream().filter(u -> u.world().equals(world) && u.x()==x && u.y()==y && u.z()==z).findFirst().orElse(null);
    }
    public void save(Unit unit) throws IOException {
        var next = new HashMap<>(units); next.put(unit.id(), unit); replace(next);
    }
    public void replace(Map<UUID, Unit> next) throws IOException {
        if (!healthy) throw new IOException("Repository write outcome unknown; operations disabled");
        validate(next);
        try { persist(next,grants); units = Map.copyOf(next); }
        catch (IOException | RuntimeException ex) { healthy = false; throw new IOException("Persistence uncertain; operations disabled", ex); }
    }
    private static void validate(Map<UUID, Unit> candidate) throws IOException {
        if(candidate.size()>100000)throw new IOException("Too many units");
        Set<UUID> owners = new HashSet<>(); Set<String> locations = new HashSet<>();
        for (var entry : candidate.entrySet()) {
            Unit u = entry.getValue();
            if (!entry.getKey().equals(u.id()) || !owners.add(u.owner()) || !locations.add(u.position()))
                throw new IOException("Duplicate unit, owner or position");
        }
    }
    private void load() throws IOException {
        Map<UUID, Unit> data = new HashMap<>();Map<UUID,Grant> grantData=new HashMap<>();
        if(Files.size(file)>32L*1024*1024)throw new IOException("Repository too large");
        byte[] encoded=Files.readAllBytes(file);
        if(encoded.length<44)throw new IOException("Truncated repository");
        byte[] body=Arrays.copyOf(encoded,encoded.length-32);
        if(!MessageDigest.isEqual(digest(body),Arrays.copyOfRange(encoded,encoded.length-32,encoded.length)))
            throw new IOException("Repository checksum mismatch");
        try (DataInputStream in = new DataInputStream(new ByteArrayInputStream(body))) {
            if(in.readInt()!=MAGIC)throw new IOException("Unsupported magic");int schema=in.readInt();
            if(schema!=1 && schema!=VERSION)throw new IOException("Unsupported schema");
            int count = in.readInt();
            if (count < 0 || count > 100000) throw new IOException("Invalid unit count");
            for (int i=0; i<count; i++) {
                UUID id=readUuid(in), owner=readUuid(in), world=readUuid(in);
                int x=in.readInt(), y=in.readInt(), z=in.readInt();
                Unit.State state=Unit.State.valueOf(in.readUTF());
                String species=in.readUTF(); int stock=in.readInt(); long elapsed=in.readLong();
                UUID operation=in.readBoolean()?readUuid(in):null; String details=in.readUTF();
                Unit u=new Unit(id,owner,world,x,y,z,state,species,stock,elapsed,operation,details);
                if (data.put(id,u)!=null) throw new IOException("Duplicate unit ID");
            }
            if(schema>=2){int grantCount=in.readInt();if(grantCount<0 || grantCount>100000)throw new IOException("Invalid grant count");
                for(int i=0;i<grantCount;i++){UUID id=readUuid(in),owner=readUuid(in);Grant g=new Grant(id,owner,Grant.State.valueOf(in.readUTF()),in.readUTF());if(grantData.put(id,g)!=null)throw new IOException("Duplicate grant ID");}}
            if (in.read()!=-1) throw new IOException("Unexpected trailing bytes");
        }
        validate(data);validateGrants(grantData); units=Map.copyOf(data);grants=Map.copyOf(grantData);
    }
    private void persist(Map<UUID, Unit> data,Map<UUID,Grant> grantData) throws IOException {
        Path temporary=Files.createTempFile(directory,"units-",".pending");
        // Preserve uncertain temporary files for manual investigation; never guess/replay them.
        ByteArrayOutputStream buffer=new ByteArrayOutputStream();
        try (DataOutputStream out=new DataOutputStream(buffer)) {
            out.writeInt(MAGIC); out.writeInt(VERSION); out.writeInt(data.size());
            for (Unit u:data.values()) {
                writeUuid(out,u.id());writeUuid(out,u.owner());writeUuid(out,u.world());
                out.writeInt(u.x());out.writeInt(u.y());out.writeInt(u.z());out.writeUTF(u.state().name());
                out.writeUTF(u.species());out.writeInt(u.stock());out.writeLong(u.elapsedTicks());
                out.writeBoolean(u.operation()!=null);if(u.operation()!=null)writeUuid(out,u.operation());
                out.writeUTF(u.operationDetails());
            }
            out.writeInt(grantData.size());
            for(Grant g:grantData.values()){writeUuid(out,g.id());writeUuid(out,g.owner());out.writeUTF(g.state().name());out.writeUTF(g.evidence());}
            out.flush();
        }
        byte[] body=buffer.toByteArray();
        if(body.length>32*1024*1024-32)throw new IOException("Repository exceeds validated size limit");
        try(FileChannel channel=FileChannel.open(temporary,StandardOpenOption.WRITE);
            DataOutputStream out=new DataOutputStream(Channels.newOutputStream(channel))) {
            out.write(body);out.write(digest(body));faults.at("after-write");out.flush();
            faults.at("before-file-force");channel.force(true);faults.at("after-file-force");
        }
        faults.at("before-rename");
        Files.move(temporary,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
        faults.at("after-rename");
        try(FileChannel dir=FileChannel.open(directory,StandardOpenOption.READ)){
            faults.at("before-directory-force");dir.force(true);faults.at("after-directory-force");
        }
    }
    private static byte[] digest(byte[] bytes)throws IOException {
        try{return MessageDigest.getInstance("SHA-256").digest(bytes);}
        catch(NoSuchAlgorithmException ex){throw new IOException("Missing SHA-256",ex);}
    }
    private static UUID readUuid(DataInputStream in)throws IOException{return new UUID(in.readLong(),in.readLong());}
    private static void writeUuid(DataOutputStream out,UUID id)throws IOException{out.writeLong(id.getMostSignificantBits());out.writeLong(id.getLeastSignificantBits());}
    public void close() throws IOException { try { lock.release(); } finally { lockChannel.close(); } }
}
