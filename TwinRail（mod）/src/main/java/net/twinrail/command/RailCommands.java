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
import net.minecraft.commands.arguments.StringArgument;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.twinrail.service.RailActions;

/** /rail commands: the text fallback for everything the planner and map items do. */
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
				.then(literal("replan").executes(context -> report(context.getSource(),
						RailActions.plan(context.getSource().getServer(), context.getSource().getLevel()))))
				.then(literal("build").executes(context -> report(context.getSource(),
						RailActions.build(context.getSource().getServer(), context.getSource().getLevel(),
								context.getSource().getPlayer()))))
				.then(literal("resume").executes(context -> report(context.getSource(),
						RailActions.resume(context.getSource().getServer(), context.getSource().getLevel(),
								context.getSource().getPlayer()))))
				.then(literal("stop").executes(context -> report(context.getSource(),
						RailActions.stop(context.getSource().getServer()))))
				.then(literal("forbid")
						.then(literal("clear").executes(context -> report(context.getSource(),
								RailActions.clearForbidden(context.getSource().getServer())))))
				.then(literal("line")
						.then(literal("list").executes(context -> report(context.getSource(),
								RailActions.lineList(context.getSource().getServer()))))
						.then(literal("new")
								.then(argument("name", StringArgument.Greedy.INSTANCE.toBrigadier())
										.executes(context -> report(context.getSource(),
												RailActions.lineNew(context.getSource().getServer(),
														StringArgument.getString(context, "name"))))))
						.then(literal("use")
								.then(argument("number", IntegerArgument.integer(1, 999))
										.executes(context -> report(context.getSource(),
												RailActions.lineUse(context.getSource().getServer(),
														IntegerArgument.getInteger(context, "number"))))))
						.then(literal("rename")
								.then(argument("name", StringArgument.Greedy.INSTANCE.toBrigadier())
										.executes(context -> report(context.getSource(),
												RailActions.lineRename(context.getSource().getServer(),
														StringArgument.getString(context, "name")))))))
				.then(literal("materials").executes(context -> {
					ServerPlayer player = context.getSource().getPlayer();
					if (player == null) {
						return report(context.getSource(), RailActions.Result.fail("这个命令要在游戏里由玩家执行"));
					}
					return report(context.getSource(), RailActions.materialReport(context.getSource().getServer(),
							context.getSource().getLevel(), player));
				}))
				.then(literal("matbox")
						.then(literal("near").executes(context -> {
							ServerPlayer player = context.getSource().getPlayer();
							if (player == null) {
								return report(context.getSource(), RailActions.Result.fail("这个命令要在游戏里由玩家执行"));
							}
							return report(context.getSource(), RailActions.addNearbyMaterialBoxes(
									context.getSource().getServer(), context.getSource().getLevel(), player, 16));
						}))
						.then(literal("clear").executes(context -> report(context.getSource(),
								RailActions.clearMaterialBoxes(context.getSource().getServer())))))
				.then(literal("style")
						.then(literal("reset").executes(context -> report(context.getSource(),
								RailActions.setStyles(context.getSource().getServer(), "", "", "", ""))))
						.then(literal("base").then(argument("id", StringArgument.Greedy.INSTANCE.toBrigadier())
								.executes(context -> style(context, "base", StringArgument.getString(context, "id")))))
						.then(literal("fence").then(argument("id", StringArgument.Greedy.INSTANCE.toBrigadier())
								.executes(context -> style(context, "fence", StringArgument.getString(context, "id")))))
						.then(literal("lamp").then(argument("id", StringArgument.Greedy.INSTANCE.toBrigadier())
								.executes(context -> style(context, "lamp", StringArgument.getString(context, "id")))))
						.then(literal("pillar").then(argument("id", StringArgument.Greedy.INSTANCE.toBrigadier())
								.executes(context -> style(context, "pillar", StringArgument.getString(context, "id"))))))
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

	private static int style(CommandContext<CommandSourceStack> context, String key, String id) {
		return report(context.getSource(), RailActions.setStyle(context.getSource().getServer(), key, id));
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
