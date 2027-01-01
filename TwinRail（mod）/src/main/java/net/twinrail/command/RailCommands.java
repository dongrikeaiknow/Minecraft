package net.twinrail.command;

import static net.minecraft.commands.Commands.argument;
import static net.minecraft.commands.Commands.literal;

import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.context.CommandContext;
import com.mojang.brigadier.exceptions.CommandSyntaxException;

import net.minecraft.commands.CommandPermissionLevels;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.commands.arguments.IntegerArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.twinrail.service.RailActions;

/** /rail commands: mark start and end, plan, build, stop, status, undo. The planner item does the same. */
public final class RailCommands {
	private static final int MIN_COORD = -30000000;
	private static final int MAX_COORD = 30000000;

	private RailCommands() {
	}

	public static void register(CommandDispatcher<CommandSourceStack> dispatcher) {
		dispatcher.register(literal("rail")
				.requires(Commands.hasPermission(CommandPermissionLevels.LEVEL_GAMEMASTERS))
				.then(literal("pos")
						.then(literal("start")
								.executes(context -> setPos(context, true))
								.then(argument("x", IntegerArgument.integer(MIN_COORD, MAX_COORD))
										.then(argument("z", IntegerArgument.integer(MIN_COORD, MAX_COORD))
												.executes(context -> setPosAt(context, true)))))
						.then(literal("end")
								.executes(context -> setPos(context, false))
								.then(argument("x", IntegerArgument.integer(MIN_COORD, MAX_COORD))
										.then(argument("z", IntegerArgument.integer(MIN_COORD, MAX_COORD))
												.executes(context -> setPosAt(context, false)))))
						.then(literal("clear").executes(context -> report(context.getSource(),
								RailActions.clearPos(context.getSource().getServer())))))
				.then(literal("plan").executes(context -> report(context.getSource(),
						RailActions.plan(context.getSource().getServer(), context.getSource().getLevel()))))
				.then(literal("build").executes(context -> report(context.getSource(),
						RailActions.build(context.getSource().getServer(), context.getSource().getLevel()))))
				.then(literal("stop").executes(context -> report(context.getSource(),
						RailActions.stop(context.getSource().getServer()))))
				.then(literal("status").executes(context -> {
					context.getSource().sendSuccess(() -> Component.literal(
							RailActions.status(context.getSource().getServer())), false);
					return 1;
				}))
				.then(literal("undo").executes(context -> report(context.getSource(),
						RailActions.undo(context.getSource().getServer(), context.getSource().getLevel())))));
	}

	private static int setPos(CommandContext<CommandSourceStack> context, boolean start)
			throws CommandSyntaxException {
		ServerPlayer player = context.getSource().getPlayerOrException();
		BlockPos pos = player.blockPosition();
		return report(context.getSource(), RailActions.setPos(context.getSource().getServer(),
				context.getSource().getLevel(), start, pos.getX(), pos.getZ()));
	}

	private static int setPosAt(CommandContext<CommandSourceStack> context, boolean start) {
		int x = IntegerArgument.getInteger(context, "x");
		int z = IntegerArgument.getInteger(context, "z");
		return report(context.getSource(), RailActions.setPos(context.getSource().getServer(),
				context.getSource().getLevel(), start, x, z));
	}

	private static int report(CommandSourceStack source, RailActions.Result result) {
		if (result.ok()) {
			source.sendSuccess(() -> Component.literal(result.message()), true);
			return 1;
		}
		source.sendFailure(Component.literal(result.message()));
		return 0;
	}
}
