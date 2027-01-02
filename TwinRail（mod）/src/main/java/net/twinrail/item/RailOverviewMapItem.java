package net.twinrail.item;

import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.level.Level;

/** The overview map item: right-click opens the read-only line overview (view lines, switch, rename). */
public final class RailOverviewMapItem extends Item {
	public RailOverviewMapItem(Properties properties) {
		super(properties);
	}

	@Override
	public InteractionResult use(Level level, Player player, InteractionHand hand) {
		if (level.isClientSide()) {
			net.twinrail.client.ClientHooks.openOverview();
		}
		return InteractionResult.SUCCESS;
	}

	@Override
	public InteractionResult useOn(UseOnContext context) {
		if (context.getLevel().isClientSide()) {
			net.twinrail.client.ClientHooks.openOverview();
		}
		return InteractionResult.SUCCESS;
	}
}
