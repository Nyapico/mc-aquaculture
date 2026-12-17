package net.domcraft.aquaculture;

import com.yourserver.fishingsystem.FishingSystem;
import com.yourserver.fishingsystem.fish.FishData;
import com.yourserver.fishingsystem.item.ItemManager;
import com.yourserver.fishingsystem.util.PDCKeys;
import net.kyori.adventure.text.Component;
import org.bukkit.*;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import java.util.List;

public final class FishItems {
    public static final NamespacedKey ORIGIN = new NamespacedKey("domaquaculture","origin");
    public static final NamespacedKey BLOCK = new NamespacedKey("domaquaculture","block");
    private FishItems() { }
    public static ItemStack block() {
        ItemStack item=new ItemStack(Material.CAULDRON);
        item.editMeta(meta->{meta.displayName(Component.text("養殖水槽"));
            meta.lore(List.of(Component.text("同種の通常魚2匹を登録"),Component.text("10分で料理用魚1匹・在庫上限16匹")));
            meta.getPersistentDataContainer().set(BLOCK,PersistentDataType.BYTE,(byte)1);});
        return item;
    }
    public static boolean isBlock(ItemStack item) {
        return item!=null && item.hasItemMeta() && item.getType()==Material.CAULDRON &&
            Byte.valueOf((byte)1).equals(item.getItemMeta().getPersistentDataContainer().get(BLOCK,PersistentDataType.BYTE));
    }
    public static FishData parent(ItemStack item) {
        if(item==null || !item.hasItemMeta() || item.getAmount()<1)return null;
        var pdc=item.getItemMeta().getPersistentDataContainer();
        if(pdc.has(ORIGIN) || !"fish".equals(pdc.get(PDCKeys.ITEM_TYPE,PersistentDataType.STRING)))return null;
        String rank=ItemManager.getRank(item);
        if(rank==null || !List.of("D","C","B","A","S","SS","SSS").contains(rank))return null;
        String id=ItemManager.getFishId(item);
        return id==null?null:FishingSystem.getPlugin().getFishManager().getFishById(id);
    }
    public static ItemStack output(FishData fish, int amount, String ingredient) {
        // Reuse the existing factory/model, then remove every FishingSystem reward/sale tag.
        ItemStack result=ItemManager.createFishItem(fish.id(),fish.displayName(),fish.rarity(),List.of(),fish.customModelData(),"D",0,0,0);
        result.editMeta(meta->{
            var pdc=meta.getPersistentDataContainer();
            for(var key:List.copyOf(pdc.getKeys())) if(key.getNamespace().equals("fishingsystem"))pdc.remove(key);
            pdc.set(ORIGIN,PersistentDataType.BYTE,(byte)1);
            pdc.set(new NamespacedKey("cookingplugin","item_type"),PersistentDataType.STRING,"ingredient");
            pdc.set(new NamespacedKey("cookingplugin","ingredient_id"),PersistentDataType.STRING,ingredient);
            meta.displayName(Component.text("料理用").append(meta.displayName()).append(Component.text("（NPC売値0）")));
            meta.lore(List.of(Component.text("養殖魚・料理専用・NPC売却不可"),Component.text("釣り報酬・ポイント換金の対象外")));
        });
        result.setAmount(amount);return result;
    }
}
