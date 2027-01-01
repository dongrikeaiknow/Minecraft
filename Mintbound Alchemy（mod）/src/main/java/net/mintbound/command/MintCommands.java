package net.mintbound.command;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.IntegerArgument;
import net.minecraft.commands.CommandPermissionLevels;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.mintbound.econ.Economy;

/** /mint 命令：balance、list、buy、reload（reload 仅 OP）。 */
public final class MintCommands {
	private MintCommands() {
	}

	public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
		dispatcher.register(Commands.literal("mint")
				.then(Commands.literal("balance").executes(context -> balance(context)))
				.then(Commands.literal("list").executes(context -> list(context)))
				.then(Commands.literal("buy")
						.then(Commands.argument("index", IntegerArgument.integer(1))
								.executes(context -> buy(context, 1))
								.then(Commands.argument("count", IntegerArgument.integer(1, 64))
										.executes(context -> buy(context, IntegerArgument.getInteger(context, "count"))))))
				.then(Commands.literal("reload")
						.requires(Commands.hasPermission(CommandPermissionLevels.LEVEL_GAMEMASTERS))
						.executes(context -> {
							Economy.load(context.getSource().getServer());
							context.getSource().sendSuccess(() -> Component.literal("[铸币炼金] 配置已重载"), false);
							return 1;
						})));
	}

	private static int balance(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
		ServerPlayer player = context.getSource().getPlayerOrException();
		context.getSource().sendSuccess(() -> Component.literal(Economy.balanceText(player)), false);
		return 1;
	}

	private static int list(CommandContext<CommandSourceStack> context) throws CommandSyntaxException {
		ServerPlayer player = context.getSource().getPlayerOrException();
		Economy.sendPriceList(player);
		return 1;
	}

	private static int buy(CommandContext<CommandSourceStack> context, int count) throws CommandSyntaxException {
		ServerPlayer player = context.getSource().getPlayerOrException();
		int index = IntegerArgument.getInteger(context, "index");
		Economy.TradeResult result = Economy.buy(player, index, count);
		if (result.ok()) {
			context.getSource().sendSuccess(() -> Component.literal(result.message()), false);
			return 1;
		}
		context.getSource().sendFailure(Component.literal(result.message()));
		return 0;
	}
}
