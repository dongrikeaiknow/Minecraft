package net.twinrail.network;

import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.twinrail.plan.AStarPlanner;
import net.twinrail.service.RailActions;

/** One button or map click from the map screen to the server. */
public record MapActionPayload(int action, int cx, int cz) implements CustomPacketPayload {
	public static final int SET_START = 0;
	public static final int SET_END = 1;
	public static final int FORBID = 2;
	public static final int ERASE = 3;
	public static final int PLAN = 4;
	public static final int BUILD = 5;
	public static final int PAUSE = 6;
	public static final int RESUME = 7;
	public static final int CLEAR_FORBID = 8;
	public static final int CLEAR_POS = 9;
	public static final int UNDO = 10;
	public static final int REFRESH = 11;
	public static final int PREV_LINE = 12;
	public static final int NEXT_LINE = 13;
	public static final int FORBID_3X3 = 14;
	public static final int FORBID_5X5 = 15;
	public static final int TOGGLE_SWITCH = 16;
	public static final int TOGGLE_WAYPOINT = 17;
	public static final int SELECT_ROUTE = 18;
	public static final int WATER_SOFT = 19;
	public static final int CLEAR_WAYPOINTS = 20;
	public static final int CLEAR_SOFT = 21;
	public static final int TOGGLE_SOFT = 22;
	public static final int SELECT_LINE = 23;
	/** Split the clicked line at this cell and mark a junction there (two independent lines). */
	public static final int SPLIT_LINE = 24;
	/** Create a fresh blank line and make it active, so a new route does not replace the current one. */
	public static final int NEW_LINE = 25;
	/** Register containers within 16 blocks of the line start as material boxes. */
	public static final int NEAR_MATERIAL_BOX = 26;
	/** Clear all material box registrations of the active line. */
	public static final int CLEAR_MATERIAL_BOX = 27;
	/** Show the exact material list vs material boxes and backpack. */
	public static final int MATERIAL_REPORT = 28;
	/** Client asks for the block ghost positions of the route around the player (build projection). */
	public static final int PROJECTION = 29;
	/** Undo the last marker edit (start/end, forbidden, soft, waypoint, switch, material box) of the active line. */
	public static final int UNDO_MARKS = 30;
	/** Switch to the previous / next line that has a planned route (planning map's "上一个 / 下一个"). */
	public static final int PREV_PLANNED = 31;
	public static final int NEXT_PLANNED = 32;
	/** Connect the two lines whose ends meet at this cell into one line (counterpart of SPLIT_LINE). */
	public static final int CONNECT_LINE = 33;

	public static final Type<MapActionPayload> TYPE = new Type<>(
			Identifier.fromNamespaceAndPath("twinrail", "map_action"));
	public static final StreamCodec<RegistryFriendlyByteBuf, MapActionPayload> CODEC = StreamCodec.of(
			(RegistryFriendlyByteBuf buf, MapActionPayload p) -> {
				buf.writeVarInt(p.action);
				buf.writeInt(p.cx);
				buf.writeInt(p.cz);
			},
			buf -> new MapActionPayload(buf.readVarInt(), buf.readInt(), buf.readInt()));

	@Override
	public Type<? extends CustomPacketPayload> type() {
		return TYPE;
	}

	public static void handle(MapActionPayload payload, IPayloadContext context) {
		context.enqueueWork(() -> {
			if (!(context.player() instanceof ServerPlayer player)) {
				return;
			}
			ServerLevel level = player.level();
			MinecraftServer server = level.getServer();
			if (payload.action == PROJECTION) {
				net.neoforged.neoforge.network.PacketDistributor.sendToPlayer(player,
						RailActions.project(level, player));
				return;
			}
			RailActions.Result result;
			switch (payload.action) {
				case SET_START -> result = RailActions.setPos(server, level, true,
						AStarPlanner.center(payload.cx), AStarPlanner.center(payload.cz));
				case SET_END -> result = RailActions.setPos(server, level, false,
						AStarPlanner.center(payload.cx), AStarPlanner.center(payload.cz));
				case FORBID -> result = RailActions.setForbidden(server, level, payload.cx, payload.cz, true);
				case ERASE -> result = RailActions.setForbidden(server, level, payload.cx, payload.cz, false);
				case PLAN -> result = RailActions.plan(server, level);
				case BUILD -> result = RailActions.build(server, level, player);
				case PAUSE -> result = RailActions.stop(server);
				case RESUME -> result = RailActions.resume(server, level, player);
				case CLEAR_FORBID -> result = RailActions.clearForbidden(server);
				case CLEAR_POS -> result = RailActions.clearPos(server);
				case UNDO -> result = RailActions.undo(server, level);
				case UNDO_MARKS -> result = RailActions.undoMarks(server, level);
				case REFRESH -> result = new RailActions.Result(true, "");
				case PREV_LINE -> result = RailActions.lineStep(server, -1);
				case NEXT_LINE -> result = RailActions.lineStep(server, 1);
				case PREV_PLANNED -> result = RailActions.plannedStep(server, -1);
				case NEXT_PLANNED -> result = RailActions.plannedStep(server, 1);
				case FORBID_3X3 -> result = RailActions.forbidAround(server, level, player, 1);
				case FORBID_5X5 -> result = RailActions.forbidAround(server, level, player, 2);
				case TOGGLE_SWITCH -> result = RailActions.toggleSwitch(server, level, payload.cx, payload.cz);
				case TOGGLE_WAYPOINT -> result = RailActions.toggleWaypoint(server, level, payload.cx, payload.cz);
				case TOGGLE_SOFT -> result = RailActions.setSoft(server, level, payload.cx, payload.cz);
				case SELECT_ROUTE -> result = RailActions.selectRoute(server, level, payload.cx);
				case WATER_SOFT -> result = RailActions.markWaterSoft(server, level);
				case CLEAR_WAYPOINTS -> result = RailActions.clearWaypoints(server);
				case CLEAR_SOFT -> result = RailActions.clearSoft(server);
				case SELECT_LINE -> result = RailActions.selectLine(server, payload.cx);
				case SPLIT_LINE -> result = RailActions.splitAt(server, level, payload.cx, payload.cz);
				case CONNECT_LINE -> result = RailActions.connectAt(server, level, payload.cx, payload.cz);
				case NEW_LINE -> result = RailActions.lineNew(server, "");
				case NEAR_MATERIAL_BOX -> result = RailActions.addNearbyMaterialBoxes(server, level, player, 16);
				case CLEAR_MATERIAL_BOX -> result = RailActions.clearMaterialBoxes(server);
				case MATERIAL_REPORT -> result = RailActions.materialReport(server, level, player);
				default -> result = RailActions.Result.fail("未知操作");
			}
			MapStatePayload.send(player, result.message(), result.ok());
		});
	}
}
