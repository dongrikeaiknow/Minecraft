package net.mintbound.client;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.PacketDistributor;
import net.mintbound.econ.Economy;
import net.mintbound.menu.DissolverMenu;
import net.mintbound.net.DissolvePayload;
import net.mintbound.net.PriceListPayload;

/** 溶解器界面：物品格 + 卖价显示 + 溶解按钮。 */
public final class DissolverScreen extends AbstractContainerScreen<DissolverMenu> {
	public DissolverScreen(DissolverMenu menu, Inventory playerInv, Component title) {
		super(menu, playerInv, title, 176, 176);
	}

	@Override
	protected void init() {
		super.init();
		addRenderableWidget(Button.builder(Component.literal("溶解 1 个"), b -> send(false))
				.bounds(leftPos + 8, topPos + 66, 76, 16).build());
		addRenderableWidget(Button.builder(Component.literal("溶解全部"), b -> send(true))
				.bounds(leftPos + 92, topPos + 66, 76, 16).build());
	}

	private void send(boolean all) {
		net.neoforged.neoforge.client.network.ClientPacketDistributor.sendToServer(new DissolvePayload(all));
	}

	@Override
	public void extractBackground(GuiGraphicsExtractor g) {
		super.extractBackground(g);
		int l = leftPos;
		int t = topPos;
		g.fill(l, t, l + imageWidth, t + imageHeight, 0xF0101015);
		g.outline(l, t, l + imageWidth, t + imageHeight, 0xFF5A5A6A);
		for (Slot slot : menu.slots) {
			g.fill(l + slot.x - 1, t + slot.y - 1, l + slot.x + 17, t + slot.y + 17, 0xFF2A2A35);
			g.outline(l + slot.x - 1, t + slot.y - 1, l + slot.x + 17, t + slot.y + 17, 0xFF55555F);
		}
	}

	@Override
	protected void extractLabels(GuiGraphicsExtractor g) {
		g.text(font, title, leftPos + 8, topPos + 6, 0xFFE8C878);
		String balance = "余额 " + Economy.totalValue(minecraft.player) + " 铜";
		g.text(font, balance, leftPos + imageWidth - 8 - font.width(balance), topPos + 6, 0xFFAAAAAA);

		ItemStack held = menu.inputStack();
		if (held.isEmpty()) {
			g.text(font, "放入要溶解的物品，点下方按钮", leftPos + 8, topPos + 48, 0xFF888890);
		} else {
			PriceListPayload.Entry entry = PriceListPayload.LAST_MAP.get(Economy.idOf(held.getItem()));
			if (entry == null || entry.sellMilli() <= 0) {
				g.text(font, "这个物品没有定价，不能溶解", leftPos + 8, topPos + 48, 0xFFE08080);
			} else {
				String line = "卖出 " + Economy.formatMilli(entry.sellMilli()) + "/个 · 1个=" + (entry.sellMilli() * held.getCount() / Economy.MILLI) + "铜";
				g.text(font, line, leftPos + 8, topPos + 48, 0xFFC8C8D0);
				g.text(font, "卖出含 " + Economy.lossPercent() + " 损耗；不足 1 铜的零头会拒收/舍去", leftPos + 8, topPos + 58, 0xFF888890);
			}
		}
	}
}
