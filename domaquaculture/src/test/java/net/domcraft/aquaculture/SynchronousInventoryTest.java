package net.domcraft.aquaculture;

import java.lang.reflect.*;
import java.nio.file.*;
import java.util.*;
import java.util.logging.Logger;
import org.bukkit.*;
import org.bukkit.entity.Player;
import org.bukkit.inventory.*;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;
import sun.misc.Unsafe;

/** Exercises the real synchronous update method with API proxies; no server/DB. */
public final class SynchronousInventoryTest {
    static int checks, writes; static boolean primary=true,online=true,locked;
    static Plugin bridge; static ItemStack[] contents=new ItemStack[36];
    static final UUID OWNER=UUID.randomUUID(),WORLD=UUID.randomUUID();
    public static final class Manager { public boolean isJoinSyncLocked(UUID id){return locked;} }
    public static final class Handler { public Manager getMySqlDataManager(){return new Manager();} }
    public static final class Bridge extends JavaPlugin { public static Handler mySqlConnectionHandler=new Handler(); }
    static final class Item extends ItemStack {
        final int amount; Item(int n){super();amount=n;}
        @Override public Material getType(){return Material.COD;}
        @Override public int getAmount(){return amount;}
        @Override public ItemStack clone(){return new Item(amount);}
        @Override public boolean equals(Object o){return o instanceof Item i&&amount==i.amount;}
        @Override public int hashCode(){return amount;}
    }
    static void check(boolean yes,String label){if(!yes)throw new AssertionError(label);checks++;}
    @SuppressWarnings("unchecked") static <T>T proxy(Class<T> type,InvocationHandler h){return (T)Proxy.newProxyInstance(type.getClassLoader(),new Class<?>[]{type},h);}
    static void field(Class<?> type,Object target,String name,Object value)throws Exception{Field f=type.getDeclaredField(name);f.setAccessible(true);f.set(target,value);}
    static Object empty(Method m){if(m.getReturnType()==boolean.class)return false;if(m.getReturnType()==int.class)return 0;if(m.getReturnType()==long.class)return 0L;return null;}
    public static void main(String[] args)throws Exception {
        Field uf=Unsafe.class.getDeclaredField("theUnsafe");uf.setAccessible(true);Unsafe unsafe=(Unsafe)uf.get(null);
        Bridge mpb=(Bridge)unsafe.allocateInstance(Bridge.class);field(JavaPlugin.class,mpb,"isEnabled",true);
        check(DomAquaculturePlugin.joinSyncReady(null,OWNER),"MPB absent allowed");
        check(DomAquaculturePlugin.joinSyncReady(mpb,OWNER),"MPB without receipt API allowed");
        locked=true;check(!DomAquaculturePlugin.joinSyncReady(mpb,OWNER),"join sync blocks operation");locked=false;
        field(JavaPlugin.class,mpb,"isEnabled",false);check(!DomAquaculturePlugin.joinSyncReady(mpb,OWNER),"disabled bridge fails closed");field(JavaPlugin.class,mpb,"isEnabled",true);
        check(!DomAquaculturePlugin.joinSyncReady(new Object(),OWNER),"unknown bridge fails closed");
        PlayerInventory inventory=proxy(PlayerInventory.class,(p,m,a)->switch(m.getName()){
            case "getStorageContents"->contents.clone();
            case "setStorageContents"->{check(primary,"mutation on main thread");contents=((ItemStack[])a[0]).clone();writes++;yield null;}
            default->empty(m);
        });
        Player player=proxy(Player.class,(p,m,a)->switch(m.getName()){
            case "getUniqueId"->OWNER;case "isOnline"->online;case "isDead"->false;case "getInventory"->inventory;
            case "sendMessage"->null;default->empty(m);
        });
        PluginManager plugins=proxy(PluginManager.class,(p,m,a)->m.getName().equals("getPlugin")?bridge:empty(m));
        Server server=proxy(Server.class,(p,m,a)->switch(m.getName()){
            case "isPrimaryThread"->primary;case "getPluginManager"->plugins;case "getWorld"->null;case "getLogger"->Logger.getLogger("test");
            case "getName","getVersion","getBukkitVersion"->"test";default->empty(m);
        });field(Bukkit.class,null,"server",server);
        DomAquaculturePlugin plugin=(DomAquaculturePlugin)unsafe.allocateInstance(DomAquaculturePlugin.class);
        field(JavaPlugin.class,plugin,"server",server);field(JavaPlugin.class,plugin,"logger",Logger.getLogger("test"));
        Method update=DomAquaculturePlugin.class.getDeclaredMethod("updateInventory",Player.class,ItemStack[].class,ItemStack[].class,Unit.class);update.setAccessible(true);
        Path scratch=Files.createTempDirectory("sync-inventory-");
        Unit empty=new Unit(UUID.randomUUID(),OWNER,WORLD,0,64,0,Unit.State.EMPTY,"",0,0,null,"");
        try(UnitRepository repo=new UnitRepository(scratch)){
            field(DomAquaculturePlugin.class,plugin,"repository",repo);repo.save(empty);
            contents[0]=new Item(2);ItemStack[] before=contents.clone(),after=new ItemStack[36];
            check((boolean)update.invoke(plugin,player,before,after,null),"synchronous inventory success without MPB");
            check(contents[0]==null,"inventory finalized before return");
            bridge=mpb;before=contents.clone();after=contents.clone();after[1]=new Item(3);
            locked=true;int prior=writes;check(!(boolean)update.invoke(plugin,player,before,after,null),"join-sync update refused");
            check(writes==prior,"locked update changes nothing");locked=false;
            primary=false;check(!(boolean)update.invoke(plugin,player,before,after,null),"async call refused");primary=true;
            online=false;check(!(boolean)update.invoke(plugin,player,before,after,null),"offline player refused");online=true;
            check(!(boolean)update.invoke(plugin,player,before,after,empty.registered("tuna")),"missing tank refused");
            check(writes==prior,"all prechecks before inventory mutation");
            check((boolean)update.invoke(plugin,player,before,after,null),"update succeeds with MPB lacking receipt API");
            check(contents[1].getAmount()==3&&repo.grants().isEmpty(),"delivery final with no grant journal");
            Unit stocked=new Unit(empty.id(),OWNER,WORLD,0,64,0,Unit.State.ACTIVE,"tuna",3,40,null,"");repo.save(stocked.claimed());
            check(repo.owner(OWNER).stock()==0&&repo.owner(OWNER).operation()==null&&repo.owner(OWNER).elapsedTicks()==40,"claim stores final state without receipt marker");
            ItemStack[] stale=new ItemStack[36];prior=writes;
            check(!(boolean)update.invoke(plugin,player,stale,after,null)&&writes==prior,"changed inventory rejected");
            Grant old=new Grant(UUID.randomUUID(),OWNER,Grant.State.RECOVERY_REQUIRED,"legacy");repo.saveGrant(old);
            check(!(boolean)update.invoke(plugin,player,contents.clone(),after,null)&&writes==prior,"legacy pending grant retained and blocked");
        }
        System.out.println("PASS "+checks+" synchronous inventory/join-sync checks");
    }
}
