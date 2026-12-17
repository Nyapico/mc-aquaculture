package net.domcraft.aquaculture;
import java.nio.file.*;
import java.util.*;
import java.io.IOException;

public final class UnitRepositoryTest {
    private static int checks;
    private static void check(boolean yes,String label){if(!yes)throw new AssertionError(label);checks++;}
    public static void main(String[] args)throws Exception {
        Path scratch=Files.createTempDirectory("domaquaculture-test-");
        UUID id=UUID.randomUUID(),owner=UUID.randomUUID(),world=UUID.randomUUID();
        Unit empty=new Unit(id,owner,world,1,64,2,Unit.State.EMPTY,"",0,0,null,"");
        Unit active=empty.registered("tuna");
        Unit growing=active;
        for(int i=0;i<599;i++)growing=growing.tick();
        check(growing.stock()==0 && growing.elapsedTicks()==11980,"no early production");
        growing=growing.tick();check(growing.stock()==1 && growing.elapsedTicks()==0,"exact cycle");
        for(int i=0;i<600*20;i++)growing=growing.tick();
        check(growing.stock()==16 && growing.elapsedTicks()==0,"capacity without time banking");
        Unit pending=active.pending("CLAIM: amount=3 slot=2");
        check(pending.tick().equals(pending),"pending never produces");
        try(UnitRepository repo=new UnitRepository(scratch)){
            repo.save(active);check(repo.owner(owner).equals(active),"persist active");
            boolean locked=false;try(UnitRepository ignored=new UnitRepository(scratch)){}catch(IOException ex){locked=true;}
            check(locked,"single writer lock");
            Unit duplicate=new Unit(UUID.randomUUID(),owner,world,2,64,2,Unit.State.EMPTY,"",0,0,null,"");
            boolean rejected=false;try{repo.save(duplicate);}catch(IOException ex){rejected=true;}
            check(rejected && repo.all().size()==1 && repo.healthy(),"duplicate owner rejected before write");
            repo.save(pending);
        }
        try(UnitRepository repo=new UnitRepository(scratch)){
            check(repo.owner(owner).equals(pending),"restart preserves uncertain transfer without replay");
            Path moved=scratch.resolveSibling(scratch.getFileName()+"-moved");
            Files.move(scratch,moved);
            boolean failed=false;try{repo.save(active);}catch(IOException ex){failed=true;}
            check(failed && !repo.healthy(),"write failure latches closed");
            check(repo.owner(owner).equals(pending),"failure keeps prior pending state");
            failed=false;try{repo.save(active);}catch(IOException ex){failed=true;}
            check(failed,"never retries uncertain writes");
            scratch=moved;
        }
        byte[] before=Files.readAllBytes(scratch.resolve("units.bin"));
        byte[] corrupt=before.clone();corrupt[25]^=1;Files.write(scratch.resolve("units.bin"),corrupt);
        boolean rejected=false;try(UnitRepository ignored=new UnitRepository(scratch)){}catch(IOException ex){rejected=true;}
        check(rejected,"checksum corruption refused");
        check(Arrays.equals(corrupt,Files.readAllBytes(scratch.resolve("units.bin"))),"failed load does not overwrite data");
        Path truncated=Files.createTempDirectory("domaquaculture-truncated-");
        Files.write(truncated.resolve("units.bin"),new byte[]{0,1});
        rejected=false;try(UnitRepository ignored=new UnitRepository(truncated)){}catch(IOException ex){rejected=true;}
        check(rejected,"truncated repository refused");
        System.out.println("PASS "+checks+" meaningful persistence/production checks; scratch="+scratch);
    }
}
