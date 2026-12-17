package net.domcraft.aquaculture;

import com.yourserver.fishingsystem.FishingSystem;
import com.yourserver.fishingsystem.fish.FishData;
import org.bukkit.*;
import org.bukkit.block.*;
import org.bukkit.block.data.Levelled;
import org.bukkit.command.*;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.*;
import org.bukkit.event.world.*;
import org.bukkit.inventory.*;
import org.bukkit.plugin.java.JavaPlugin;
import java.io.*;
import java.util.*;

public final class DomAquaculturePlugin extends JavaPlugin implements Listener,CommandExecutor {
    private UnitRepository repository;
    private Set<String> allowedWorlds,allowedWorldIds;
    private final Set<UUID> ticking=new HashSet<>();
    @Override public void onEnable(){
        saveDefaultConfig();allowedWorlds=Set.copyOf(getConfig().getStringList("allowed-worlds"));allowedWorldIds=Set.copyOf(getConfig().getStringList("allowed-world-uuids"));
        try{repository=new UnitRepository(getDataFolder().toPath().resolve("data"));}
        catch(IOException e){getLogger().severe(e.getMessage());getServer().getPluginManager().disablePlugin(this);return;}
        getServer().getPluginManager().registerEvents(this,this);Objects.requireNonNull(getCommand("aquaculture")).setExecutor(this);
        getServer().getScheduler().runTaskTimer(this,this::production,20,20);
        dispatch(this::reconcileWorlds);
    }
    @Override public void onDisable(){if(repository!=null)try{repository.close();}catch(IOException e){getLogger().warning("Repository close failed");}}
    private void dispatch(Runnable action){if(isEnabled())try{getServer().getScheduler().runTask(this,()->{if(isEnabled())action.run();});}catch(RuntimeException ignored){/* Plugin is shutting down. */}}
    private Unit unit(Block b){return repository==null||b==null?null:repository.position(b.getWorld().getUID(),b.getX(),b.getY(),b.getZ());}
    private boolean protectedBlock(Block b){return unit(b)!=null||unit(b.getRelative(0,1,0))!=null;}
    private boolean persist(Unit u){try{repository.save(u);return true;}catch(IOException e){getLogger().severe("Aquaculture stopped: persistence uncertain");return false;}}
    private Object mpb(){return getServer().getPluginManager().getPlugin("MySQLPlayerBridge");}
    // MPB is optional; only its existing join-sync lock is consulted.
    static boolean joinSyncReady(Object bridge,UUID owner){
        if(bridge==null)return true;
        try{
            if(!Boolean.TRUE.equals(bridge.getClass().getMethod("isEnabled").invoke(bridge)))return false;
            Object handler=bridge.getClass().getField("mySqlConnectionHandler").get(null);
            Object manager=handler.getClass().getMethod("getMySqlDataManager").invoke(handler);
            return Boolean.FALSE.equals(manager.getClass().getMethod("isJoinSyncLocked",UUID.class).invoke(manager,owner));
        }catch(ReflectiveOperationException|RuntimeException e){return false;}
    }
    private boolean admission(Player p){
        ItemStack cursor=p.getItemOnCursor();var top=p.getOpenInventory().getTopInventory().getType();
        if((cursor!=null&&!cursor.getType().isAir()) || (top!=org.bukkit.event.inventory.InventoryType.CRAFTING&&top!=org.bukkit.event.inventory.InventoryType.PLAYER)){
            p.sendMessage("持物画面を閉じ、カーソルのアイテムを戻してから操作してください。");return false;
        }
        if(Bukkit.isPrimaryThread()&&p.isOnline()&&!p.isDead()&&repository.healthy()&&!repository.pendingGrant(p.getUniqueId())&&joinSyncReady(mpb(),p.getUniqueId()))return true;
        p.sendMessage("参加同期中またはデータの確認待ちのため操作できません。アイテムは変更していません。");return false;
    }
    private boolean available(Player p,Unit u){
        if(!u.owner().equals(p.getUniqueId())){p.sendMessage("所有者だけが操作できます。");return false;}
        if(u.state()!=Unit.State.EMPTY&&u.state()!=Unit.State.ACTIVE){p.sendMessage("この水槽は保存・受渡しの確認待ちです。再実行せず管理者へ連絡してください。");return false;}
        return admission(p);
    }
    private static ItemStack[] snapshot(Player p){ItemStack[] a=p.getInventory().getStorageContents();for(int i=0;i<a.length;i++)if(a[i]!=null)a[i]=a[i].clone();return a;}
    private static void decrement(ItemStack[] a,int slot,int count){int n=a[slot].getAmount()-count;if(n<0)throw new IllegalArgumentException("Insufficient inventory");if(n==0)a[slot]=null;else a[slot].setAmount(n);}
    private static boolean storageEquals(ItemStack[] a,ItemStack[] b){return Arrays.equals(a,b);}
    private void requireBefore(Player p,ItemStack[] before)throws IOException {if(!p.isOnline()||p.isDead()||!storageEquals(before,snapshot(p)))throw new IOException("Player/session/storage changed before mutation");}
    private boolean updateInventory(Player p,ItemStack[] before,ItemStack[] after,Unit completed){
        try{
            if(!Bukkit.isPrimaryThread()||!repository.healthy()||repository.pendingGrant(p.getUniqueId())||!joinSyncReady(mpb(),p.getUniqueId()))throw new IOException("Player not ready");
            requireBefore(p,before);
            if(completed!=null&&!tankValid(completed))throw new IOException("Tank changed");
            // No async work, scheduler, receipt or player-save proof between these changes.
            p.getInventory().setStorageContents(after);
            try{if(completed!=null)repository.save(completed);}
            catch(IOException|RuntimeException e){p.getInventory().setStorageContents(before);throw e;}
            return true;
        }catch(IOException|RuntimeException e){
            if(!repository.healthy())getLogger().severe("Aquaculture stopped: persistence uncertain");
            p.sendMessage("操作を完了できませんでした。保存エラーの場合は管理者へ連絡してください。");return false;
        }
    }
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true)
    public void place(BlockPlaceEvent event){
        if(!FishItems.isBlock(event.getItemInHand()))return;
        Player p=event.getPlayer();Block b=event.getBlockPlaced();
        if(event.getHand()!=EquipmentSlot.HAND||p.getGameMode()!=GameMode.SURVIVAL||!p.hasPermission("domaquaculture.use")||!event.canBuild()||
            !allowedWorlds.contains(b.getWorld().getName())||!allowedWorldIds.contains(b.getWorld().getUID().toString())||b.getWorld().getEnvironment()!=World.Environment.NORMAL||
            repository.owner(p.getUniqueId())!=null||unit(b)!=null||!b.getRelative(0,-1,0).getType().isSolid()||!admission(p)){
            event.setCancelled(true);return;
        }
        Unit completed=new Unit(UUID.randomUUID(),p.getUniqueId(),b.getWorld().getUID(),b.getX(),b.getY(),b.getZ(),Unit.State.EMPTY,"",0,0,null,"");
        // Original event already passed protection checks. Bukkit consumes exactly one
        // held block after this handler returns, in the same server tick.
        b.setType(Material.WATER_CAULDRON,false);Levelled level=(Levelled)b.getBlockData();level.setLevel(level.getMaximumLevel());b.setBlockData(level,false);
        if(!persist(completed)){event.setCancelled(true);return;}
        p.sendMessage("養殖水槽を設置しました。同種の通常魚2匹を持って右クリックしてください。");
    }
    @EventHandler(priority=EventPriority.MONITOR,ignoreCancelled=true)
    public void interact(PlayerInteractEvent event){
        if(event.getAction()!=Action.RIGHT_CLICK_BLOCK||event.getHand()!=EquipmentSlot.HAND)return;Unit u=unit(event.getClickedBlock());if(u==null)return;
        event.setUseInteractedBlock(Event.Result.DENY);event.setUseItemInHand(Event.Result.DENY);Player p=event.getPlayer();
        if(!p.hasPermission("domaquaculture.use")||p.getGameMode()!=GameMode.SURVIVAL||!available(p,u))return;
        if(!tankValid(u)){persist(u.pending("BLOCK_MISMATCH"));return;}
        if(u.state()==Unit.State.EMPTY){register(p,u);return;}
        if(!p.getInventory().getItemInMainHand().getType().isAir()){p.sendMessage("在庫 "+u.stock()+"/16匹・次の生産まで "+((Unit.PERIOD_TICKS-u.elapsedTicks()+19)/20)+"秒。空の手で受取り。");return;}
        claim(p,u);
    }
    private String ingredient(String species){String id=getConfig().getString("cooking-ingredients."+species);if(id==null||id.isBlank())return null;
        try{Object cooking=getServer().getPluginManager().getPlugin("CookingPlugin");if(cooking==null)return null;Object manager=cooking.getClass().getMethod("getIngredientManager").invoke(cooking);return manager.getClass().getMethod("getIngredient",String.class).invoke(manager,id)!=null?id:null;}
        catch(ReflectiveOperationException|RuntimeException e){return null;}}
    private void register(Player p,Unit u){
        FishData fish=FishItems.parent(p.getInventory().getItemInMainHand());if(fish==null||ingredient(fish.id())==null){p.sendMessage("料理素材として登録済みの同種通常魚2匹が必要です。");return;}
        ItemStack[] before=snapshot(p),after=snapshot(p);int needed=2;
        for(int slot=0;slot<before.length&&needed>0;slot++){FishData f=FishItems.parent(before[slot]);if(f!=null&&f.id().equals(fish.id())){int take=Math.min(needed,before[slot].getAmount());decrement(after,slot,take);needed-=take;}}
        if(needed>0){p.sendMessage("同種の通常魚が2匹必要です。魚は消費していません。");return;}
        if(updateInventory(p,before,after,u.registered(fish.id())))p.sendMessage("親魚2匹を登録しました。10分ごとに料理用魚1匹を生産します。");
    }
    private void claim(Player p,Unit u){
        if(u.stock()==0){p.sendMessage("まだ料理用魚はありません。");return;}FishData fish=FishingSystem.getPlugin().getFishManager().getFishById(u.species());String id=ingredient(u.species());if(fish==null||id==null){p.sendMessage("魚・料理素材の定義を確認できないため受取りを停止しています。");return;}
        ItemStack[] before=snapshot(p),after=snapshot(p);int free=-1;for(int i=0;i<after.length;i++)if(after[i]==null||after[i].getType().isAir()){free=i;break;}
        if(free<0){p.sendMessage("持物に空きがありません。魚は水槽に残っています。");return;}ItemStack output=FishItems.output(fish,u.stock(),id);after[free]=output.clone();
        if(updateInventory(p,before,after,u.claimed()))p.sendMessage("料理用魚を"+u.stock()+"匹受け取りました（NPC売却不可）。");
    }
    private boolean tankValid(Unit u){World w=getServer().getWorld(u.world());if(w==null||!w.isChunkLoaded(u.x()>>4,u.z()>>4))return false;Block b=w.getBlockAt(u.x(),u.y(),u.z());if(b.getType()!=Material.WATER_CAULDRON||!b.getRelative(0,-1,0).getType().isSolid())return false;Levelled l=(Levelled)b.getBlockData();return l.getLevel()==l.getMaximumLevel();}
    private void reconcileWorlds(){if(!repository.healthy())return;for(Unit u:repository.all())if(u.state()==Unit.State.EMPTY||u.state()==Unit.State.ACTIVE){World w=getServer().getWorld(u.world());if(w!=null&&w.isChunkLoaded(u.x()>>4,u.z()>>4)&&!tankValid(u)){persist(u.pending("BLOCK_MISMATCH: committed equipment world is missing/changed; no automatic refund"));ticking.remove(u.id());}}}
    private void production(){if(!repository.healthy())return;reconcileWorlds();var next=new HashMap<UUID,Unit>();boolean changed=false;
        for(Unit u:repository.all()){Unit candidate=u;World w=getServer().getWorld(u.world());Player p=getServer().getPlayer(u.owner());boolean ready=u.state()==Unit.State.ACTIVE&&w!=null&&w.isChunkLoaded(u.x()>>4,u.z()>>4)&&p!=null&&p.isOnline()&&ingredient(u.species())!=null;
            if(ready){if(ticking.contains(u.id()))candidate=u.tick();ticking.add(u.id());}else ticking.remove(u.id());next.put(u.id(),candidate);changed|=!candidate.equals(u);}
        if(changed)try{repository.replace(next);}catch(IOException e){getLogger().severe("Production stopped: persistence uncertain");}}
    @EventHandler public void load(ChunkLoadEvent e){dispatch(this::reconcileWorlds);}
    @EventHandler public void quit(PlayerQuitEvent e){Unit u=repository.owner(e.getPlayer().getUniqueId());if(u!=null)ticking.remove(u.id());}
    @EventHandler public void unload(ChunkUnloadEvent e){for(Unit u:repository.all())if(u.world().equals(e.getWorld().getUID())&&(u.x()>>4)==e.getChunk().getX()&&(u.z()>>4)==e.getChunk().getZ())ticking.remove(u.id());}
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void breakBlock(BlockBreakEvent e){if(protectedBlock(e.getBlock())){e.setCancelled(true);e.getPlayer().sendMessage("水槽と土台は破壊できません。移設は管理者へ相談してください。");}}
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void cauldron(CauldronLevelChangeEvent e){if(unit(e.getBlock())!=null)e.setCancelled(true);}
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void explode(EntityExplodeEvent e){e.blockList().removeIf(this::protectedBlock);}
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void explode(BlockExplodeEvent e){e.blockList().removeIf(this::protectedBlock);}
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void piston(BlockPistonExtendEvent e){if(e.getBlocks().stream().anyMatch(b->protectedBlock(b)||protectedBlock(b.getRelative(e.getDirection()))))e.setCancelled(true);}
    @EventHandler(priority=EventPriority.HIGHEST,ignoreCancelled=true) public void piston(BlockPistonRetractEvent e){if(e.getBlocks().stream().anyMatch(b->protectedBlock(b)||protectedBlock(b.getRelative(e.getDirection()))))e.setCancelled(true);}
    @Override public boolean onCommand(CommandSender sender,Command command,String label,String[] args){
        if(args.length==1&&args[0].equalsIgnoreCase("status")){if(!(sender instanceof Player p)){sender.sendMessage("ゲーム内で実行してください。");return true;}Unit u=repository.owner(p.getUniqueId());sender.sendMessage(u==null?"設置済み水槽はありません。":"養殖水槽: "+u.state()+" / 在庫 "+u.stock()+"/16");return true;}
        if(args.length==2&&args[0].equalsIgnoreCase("give")&&sender.hasPermission("domaquaculture.admin")){
            Player target=getServer().getPlayerExact(args[1]);if(target==null){sender.sendMessage("オンラインのプレイヤーを指定してください。");return true;}if(!admission(target)){sender.sendMessage("参加同期中またはデータの確認待ちのため付与を停止しました。");return true;}
            ItemStack[] before=snapshot(target),after=snapshot(target);int free=-1;for(int i=0;i<after.length;i++)if(after[i]==null||after[i].getType().isAir()){free=i;break;}if(free<0){sender.sendMessage("持物に空きがありません。");return true;}
            after[free]=FishItems.block();
            if(updateInventory(target,before,after,null)){target.sendMessage("養殖水槽を受け取りました。");sender.sendMessage("養殖水槽を付与しました。");}
            else sender.sendMessage("養殖水槽の付与に失敗しました。");return true;
        }return false;
    }
}

